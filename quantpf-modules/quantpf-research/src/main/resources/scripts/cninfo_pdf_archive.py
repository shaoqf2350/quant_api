#!/usr/bin/env python3
"""CNINFO announcement PDF private archive (personal, non-public use).

Sources:
  - Announcement metadata: https://www.cninfo.com.cn/new/hisAnnouncement/query
  - PDF original:          https://static.cninfo.com.cn/<adjunctUrl>

This script:
  1. resolves the CNINFO orgId for a 6-digit code (or accepts --org-id),
  2. lists announcements in a date window,
  3. downloads only PDFs, one at a time, with a minimum interval,
  4. stores the original PDF plus a JSON sidecar (title/date/source/sha256),
  5. never uploads, publishes, or logs credentials.

Use it for personal research only. Do not redistribute PDFs or bypass anti-bot
measures. The default output directory is outside the git repository.

Backend integration:
  The Spring job passes --json and reads one JSON manifest from stdout.
  All human logs go to stderr in that mode, so stdout stays parseable.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import time
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

QUERY_URL = "https://www.cninfo.com.cn/new/hisAnnouncement/query"
MAPPING_URL = "https://www.cninfo.com.cn/new/data/szse_stock.json"
PDF_BASE = "https://static.cninfo.com.cn/"
PAGE_REFERER = "https://www.cninfo.com.cn/new/commonUrl?url=disclosure/list/notice"
UA = "QuantPF-private-archive/1.0"
try:
    MARKET = ZoneInfo("Asia/Shanghai")
except ZoneInfoNotFoundError:
    # Windows Python may not ship tzdata; China has no DST, so +08:00 is exact here.
    MARKET = timezone(timedelta(hours=8))
MAX_PDF_BYTES = 50 * 1024 * 1024


def http_json(url: str, *, data: bytes | None = None) -> dict:
    headers = {
        "User-Agent": UA,
        "Referer": PAGE_REFERER,
        "Accept": "application/json, text/plain, */*",
    }
    if data is not None:
        headers["Content-Type"] = "application/x-www-form-urlencoded; charset=UTF-8"
    req = Request(url, data=data, headers=headers, method="POST" if data else "GET")
    with urlopen(req, timeout=30) as resp:
        body = resp.read()
        if not body:
            raise RuntimeError(f"empty response: {url}")
        return json.loads(body.decode("utf-8"))


def resolve_org_id(symbol: str) -> str:
    mapping = http_json(MAPPING_URL)
    for row in mapping.get("stockList", []):
        if str(row.get("code")) == symbol:
            org_id = row.get("orgId")
            if org_id:
                return str(org_id)
    raise SystemExit(f"CNINFO mapping not found for {symbol}")


def column_for(symbol: str) -> str:
    return "sse" if symbol.startswith("6") else "szse"


def list_announcements(symbol: str, org_id: str, start: str, end: str, page_size: int) -> list[dict]:
    items: list[dict] = []
    page = 1
    while True:
        form = {
            "pageNum": str(page),
            "pageSize": str(page_size),
            "column": column_for(symbol),
            "tabName": "fulltext",
            "plate": "",
            "stock": f"{symbol},{org_id}",
            "searchkey": "",
            "secid": "",
            "category": "",
            "trade": "",
            "seDate": f"{start}~{end}",
            "sortName": "",
            "sortType": "",
            "isHLtitle": "false",
        }
        data = http_json(QUERY_URL, data=urlencode(form).encode("utf-8"))
        rows = data.get("announcements") or []
        total = int(data.get("totalRecordNum") or 0)
        items.extend(rows)
        if not rows or len(items) >= total or page * page_size >= total:
            break
        page += 1
    return items


def pdf_url(adjunct: str) -> str | None:
    raw = (adjunct or "").strip()
    if not raw or raw.startswith("/") or raw.startswith("//") or ".." in raw or ":" in raw:
        return None
    if not raw.lower().endswith(".pdf"):
        return None
    return PDF_BASE + raw


def disclosure_dt(millis: int) -> datetime:
    return datetime.fromtimestamp(millis / 1000, tz=MARKET)


def safe_part(value: str, fallback: str = "unknown") -> str:
    cleaned = re.sub(r"[^0-9A-Za-z._-]+", "_", value or "").strip("._")
    return cleaned or fallback


def download_pdf(url: str) -> tuple[bytes, str]:
    req = Request(url, headers={
        "User-Agent": UA,
        "Referer": "https://www.cninfo.com.cn/",
        "Accept": "application/pdf,*/*",
    })
    with urlopen(req, timeout=60) as resp:
        content_type = resp.headers.get("Content-Type", "")
        body = resp.read(MAX_PDF_BYTES + 1)
    if len(body) > MAX_PDF_BYTES:
        raise RuntimeError(f"PDF too large (> {MAX_PDF_BYTES} bytes)")
    if not body.startswith(b"%PDF"):
        raise RuntimeError(f"not a PDF (Content-Type={content_type!r})")
    return body, content_type


def write_atomic(path: Path, payload: bytes) -> None:
    tmp = path.with_suffix(path.suffix + ".part")
    tmp.write_bytes(payload)
    os.replace(tmp, path)


def main() -> int:
    parser = argparse.ArgumentParser(description="CNINFO PDF private archive")
    parser.add_argument("--symbol", required=True, help="6-digit code, e.g. 600519")
    parser.add_argument("--org-id", help="CNINFO orgId; omitted -> resolve from mapping")
    parser.add_argument("--from", dest="start", default=(date.today() - timedelta(days=30)).isoformat())
    parser.add_argument("--to", dest="end", default=date.today().isoformat())
    parser.add_argument("--out", default=str(Path.home() / "quant-private" / "cninfo-pdf"))
    parser.add_argument("--limit", type=int, default=20, help="max PDFs this run")
    parser.add_argument("--page-size", type=int, default=30)
    parser.add_argument("--min-interval", type=float, default=3.0, help="seconds between PDF downloads")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--json", action="store_true", help="emit one JSON manifest on stdout")
    args = parser.parse_args()

    symbol = args.symbol.strip()
    if not re.fullmatch(r"\d{6}", symbol):
        raise SystemExit("--symbol must be 6 digits")
    if args.limit < 1:
        raise SystemExit("--limit must be >= 1")

    def log(message: str) -> None:
        print(message, file=sys.stderr if args.json else sys.stdout, flush=True)

    org_id = args.org_id or resolve_org_id(symbol)
    rows = list_announcements(symbol, org_id, args.start, args.end, args.page_size)
    log(f"symbol={symbol} orgId={org_id} window={args.start}~{args.end} items={len(rows)}")

    out_root = Path(args.out).expanduser()
    downloaded = 0
    skipped = 0
    failed = 0
    candidates = 0
    records: list[dict] = []

    for row in rows:
        if downloaded >= args.limit:
            break
        url = pdf_url(row.get("adjunctUrl", ""))
        if not url:
            continue
        candidates += 1
        ann_id = safe_part(str(row.get("announcementId", "")), "no-id")
        dt = disclosure_dt(int(row.get("announcementTime") or 0))
        title = str(row.get("announcementTitle") or "").strip()
        if not title:
            failed += 1
            log(f"skip {ann_id}: empty title")
            continue
        target_dir = out_root / dt.strftime("%Y-%m-%d")
        target_dir.mkdir(parents=True, exist_ok=True)
        pdf_path = target_dir / f"{dt:%Y-%m-%d}_{symbol}_{ann_id}.pdf"
        meta_path = target_dir / f"{dt:%Y-%m-%d}_{symbol}_{ann_id}.json"

        if pdf_path.exists() and not args.force:
            skipped += 1
            existing = None
            if meta_path.exists():
                try:
                    existing = json.loads(meta_path.read_text(encoding="utf-8"))
                except Exception:
                    existing = None
            record = existing or {
                "source": "CNINFO",
                "symbol": symbol,
                "orgId": org_id,
                "announcementId": str(row.get("announcementId", "")),
                "title": title,
                "disclosureDate": dt.date().isoformat(),
                "announcementTime": int(row.get("announcementTime") or 0),
                "pdfUrl": url,
            }
            record.update({
                "downloaded": False,
                "skipped": True,
                "localPath": str(pdf_path.resolve()),
            })
            records.append(record)
            log(f"skip existing {pdf_path}")
            continue

        log(f"pdf {ann_id} {dt:%Y-%m-%d} {title}")
        log(f"  {url}")
        if args.dry_run:
            records.append({
                "source": "CNINFO",
                "symbol": symbol,
                "orgId": org_id,
                "announcementId": str(row.get("announcementId", "")),
                "title": title,
                "disclosureDate": dt.date().isoformat(),
                "announcementTime": int(row.get("announcementTime") or 0),
                "pdfUrl": url,
                "downloaded": False,
                "skipped": False,
                "dryRun": True,
            })
            continue

        try:
            body, content_type = download_pdf(url)
            write_atomic(pdf_path, body)
            digest = hashlib.sha256(body).hexdigest()
            metadata = {
                "source": "CNINFO",
                "symbol": symbol,
                "orgId": org_id,
                "announcementId": str(row.get("announcementId", "")),
                "title": title,
                "disclosureDate": dt.date().isoformat(),
                "announcementTime": int(row.get("announcementTime") or 0),
                "pdfUrl": url,
                "pdfSha256": digest,
                "pdfBytes": len(body),
                "contentType": content_type,
                "localPath": str(pdf_path.resolve()),
                "downloadedAtUtc": datetime.now(timezone.utc).isoformat(),
                "use": "personal research only; not for redistribution",
                "downloaded": True,
                "skipped": False,
            }
            meta_path.write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            records.append(metadata)
            downloaded += 1
            log(f"  saved {pdf_path} sha256={digest[:12]} bytes={len(body)}")
            if downloaded < args.limit:
                time.sleep(max(0.0, args.min_interval))
        except Exception as exc:
            failed += 1
            log(f"  failed {ann_id}: {type(exc).__name__}: {exc}")
            records.append({
                "source": "CNINFO",
                "symbol": symbol,
                "orgId": org_id,
                "announcementId": str(row.get("announcementId", "")),
                "title": title,
                "disclosureDate": dt.date().isoformat(),
                "announcementTime": int(row.get("announcementTime") or 0),
                "pdfUrl": url,
                "downloaded": False,
                "skipped": False,
                "error": f"{type(exc).__name__}: {exc}"[:500],
            })

    summary = {
        "source": "CNINFO",
        "symbol": symbol,
        "orgId": org_id,
        "windowFrom": args.start,
        "windowTo": args.end,
        "items": len(rows),
        "candidates": candidates,
        "downloaded": downloaded,
        "skipped": skipped,
        "failed": failed,
        "records": records,
    }
    if args.json:
        print(json.dumps(summary, ensure_ascii=False, separators=(",", ":")), flush=True)
    else:
        log(f"done candidates={candidates} downloaded={downloaded} skipped={skipped} failed={failed} out={out_root}")
    return 0 if failed == 0 else 2


if __name__ == "__main__":
    sys.exit(main())
