#!/usr/bin/env python3
"""ZLibClone Mock /eapi + Web Categories 服务端：用于在无真实 Z-Library 访问时测试客户端全链路。
端口：8765；启动：python3 mock_server.py [port]
客户端里把「服务器地址」设为 http://127.0.0.1:8765/ 即可。
"""
import datetime
import html
import io
import json
import re
import struct
import sys
import zipfile
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
BASE = f"http://127.0.0.1:{PORT}"

BOOKS = [
    dict(
        id=1001,
        title="示例图书：算法导论",
        author="Thomas H. Cormen",
        year="2009",
        language="english",
        extension="pdf",
        filesize=12345678,
        filesizeString="11.8 MB",
        cover="/mock/covers/1.png",
        hash="abc1001def",
        isbn="9780262033848",
        terms_hash="a1b2c3d4e5f60718293a4b5c6d7e8f01",
        description="Mock 数据：用于测试列表/详情/下载/分类映射链路。",
        href="/book/1001/abc1001def",
        kindleAvailable=True,
        sendToEmailAvailable=True,
        readOnlineAvailable=True,
        readOnlineUrl="/book/1001/abc1001def/read",
        _isUserSavedBook=False,
        date_download="2026-01-01 00:00:00",
        _categories=[17, 807, 269, 270],
    ),
    dict(
        id=1002,
        title="示例图书：深入理解计算机系统",
        author="Randal E. Bryant",
        year="2016",
        language="chinese",
        extension="epub",
        filesize=9876543,
        filesizeString="9.4 MB",
        cover="/mock/covers/2.png",
        hash="abc1002def",
        isbn="9780134092669",
        terms_hash="b2c3d4e5f60718293a4b5c6d7e8f0102",
        description="Mock 数据：第二本示例书（中文）。",
        href="/book/1002/abc1002def",
        kindleAvailable=False,
        sendToEmailAvailable=True,
        readOnlineAvailable=True,
        readOnlineUrl="/book/1002/abc1002def/read",
        _isUserSavedBook=True,
        date_download="2026-02-02 00:00:00",
        _categories=[17, 807],
    ),
    dict(
        id=1003,
        title="示例图书：设计数据密集型应用",
        author="Martin Kleppmann",
        year="2017",
        language="english",
        extension="mobi",
        filesize=5555555,
        filesizeString="5.3 MB",
        cover="/mock/covers/3.png",
        hash="abc1003def",
        isbn="9781449373320",
        terms_hash="c3d4e5f60718293a4b5c6d7e8f010203",
        description="Mock 数据：第三本示例书。",
        href="/book/1003/abc1003def",
        kindleAvailable=True,
        sendToEmailAvailable=False,
        readOnlineAvailable=False,
        readOnlineUrl=None,
        _isUserSavedBook=False,
        date_download=None,
        _categories=[17, 808, 269, 270],
    ),
]

CATEGORIES = [
    dict(
        id=17,
        name="History",
        data_name="history",
        slug="History",
        href="/category/17",
        children=[
            dict(
                id=807,
                name="Chinese History",
                type="non-fiction",
                slug="Chinese-History",
                href="/category/807/Chinese-History",
            ),
            dict(
                id=808,
                name="World History",
                type="non-fiction",
                slug="World-History",
                href="/category/808/World-History",
            ),
        ],
    ),
    dict(
        id=269,
        name="Fiction",
        data_name="fiction",
        slug="Fiction",
        href="/category/269",
        children=[
            dict(
                id=270,
                name="Historical",
                type="fiction",
                slug="Historical",
                href="/category/270/Historical",
            ),
        ],
    ),
]

SAVED = {1002}
USER = dict(
    id=42,
    email="demo@example.com",
    name="Demo User",
    kindle_email="demo@kindle.com",
    remix_userkey="demo_userkey_123",
    confirmed=1,
    isPremium=0,
    donations_active=0,
    donations_expire=None,
    downloads_today=3,
    downloads_limit=10,
    personalDomains=[],
)

COVER_COLORS = {
    "1": (47, 93, 77),     # forest green (#2F5D4D)
    "2": (59, 91, 120),    # slate blue
    "3": (122, 78, 58),    # warm terracotta
}


def make_png(width, height, rgb):
    """Build a minimal valid 8-bit RGB PNG entirely via Python stdlib (zlib + struct)."""
    r, g, b = rgb
    accent = (max(0, r - 24), max(0, g - 24), max(0, b - 24))
    spine_px = max(2, width // 8)
    raw = bytearray()
    for y in range(height):
        raw.append(0)  # PNG filter type 0 (None)
        is_border = (y < 2 or y >= height - 2)
        for x in range(width):
            if is_border or x < spine_px or x >= width - 2:
                raw.extend(accent)
            else:
                raw.extend((r, g, b))

    def chunk(tag, data):
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=9)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")


COVER_PNGS = {k: make_png(60, 80, rgb) for k, rgb in COVER_COLORS.items()}
DEFAULT_COVER_PNG = make_png(60, 80, (47, 93, 77))


def pagination(page, total, per=10):
    pages = max(1, (total + per - 1) // per)
    return dict(
        limit=per,
        current=page,
        before=page - 1 if page > 1 else False,
        next=page + 1 if page < pages else False,
        total_items=total,
        total_pages=pages,
    )


def public_book(b):
    out = {k: v for k, v in b.items() if not k.startswith("_")}
    out["_isUserSavedBook"] = b["id"] in SAVED
    return out


def slim(b):
    return {
        k: b[k]
        for k in (
            "id",
            "title",
            "author",
            "year",
            "language",
            "extension",
            "filesize",
            "filesizeString",
            "cover",
            "hash",
            "isbn",
            "terms_hash",
        )
    }


def normalize_isbn(raw):
    return re.sub(r"[-\s]+", "", raw or "").lower()


def find_category(cat_id):
    for root in CATEGORIES:
        if root["id"] == cat_id:
            return root
        for sub in root["children"]:
            if sub["id"] == cat_id:
                return sub
    return None


def books_in_category(cat_id, language=""):
    lang = (language or "").strip().lower()
    matched = []
    for b in BOOKS:
        if cat_id not in b.get("_categories", ()):
            continue
        if lang and b.get("language", "").strip().lower() != lang:
            continue
        matched.append(b)
    return matched


def render_categories_html():
    parts = [
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>Categories</title></head><body>",
        "<div class=\"categories-list\">",
    ]
    for root in CATEGORIES:
        parts.append(
            f'<h3 class="category-name" data-id="{root["id"]}" data-name="{html.escape(root["data_name"], quote=True)}">'
            f'<a href="{html.escape(root["href"], quote=True)}">{html.escape(root["name"])}</a></h3>'
        )
        parts.append("<ul>")
        for sub in root["children"]:
            count = len(books_in_category(sub["id"]))
            parts.append(
                f'<li class="subcategory-name" data-name="{html.escape(sub["name"], quote=True)}" '
                f'data-type="{html.escape(sub["type"], quote=True)}">'
                f'<a href="{html.escape(sub["href"], quote=True)}">{html.escape(sub["name"])} ({count})</a></li>'
            )
        parts.append("</ul>")
    parts.append("</div></body></html>")
    return "\n".join(parts)


def render_category_books_html(cat, language="", page=1):
    search_action = f"/category/{cat['id']}/{cat['slug']}/s/"
    all_books = books_in_category(cat["id"], language)
    per_page = 50
    total_pages = max(1, (len(all_books) + per_page - 1) // per_page)
    cur_page = max(1, page)
    start = (cur_page - 1) * per_page
    page_books = all_books[start : start + per_page]

    if language:
        base_url = f"{search_action}?languages%5B0%5D={quote(language)}&page=%number%"
    else:
        base_url = f"/category/{cat['id']}/{cat['slug']}?page=%number%"

    parts = [
        f"<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>{html.escape(cat['name'])}</title></head><body>",
        f'<form id="searchForm" action="{html.escape(search_action, quote=True)}" method="get"></form>',
    ]
    if page_books:
        for b in page_books:
            parts.append(
                '<div class="book-item resItemBoxBooks">'
                f'<z-bookcard id="{b["id"]}" isbn="{html.escape(b["isbn"], quote=True)}" '
                f'termshash="{html.escape(b["terms_hash"], quote=True)}" '
                f'href="{html.escape(b["href"], quote=True)}" '
                f'language="{html.escape(b["language"], quote=True)}" '
                f'year="{html.escape(str(b["year"]), quote=True)}" '
                f'extension="{html.escape(b["extension"], quote=True)}" '
                f'filesize="{html.escape(b["filesizeString"], quote=True)}">'
                f'<div slot="title">{html.escape(b["title"])}</div>'
                f'<div slot="author">{html.escape(b["author"])}</div>'
                f'<img data-src="{html.escape(b["cover"], quote=True)}">'
                "</z-bookcard></div>"
            )
    else:
        parts.append('<div class="notFound">nothing has been found</div>')

    parts.append(
        f"<script>var pagerOptions = {{pagesTotal: {total_pages}, pageCurrent: {cur_page}, "
        f"baseUrl: '{base_url}'}};</script>"
    )
    parts.append("</body></html>")
    return "\n".join(parts)


class H(BaseHTTPRequestHandler):
    server_version = "ZLibMock/1.3"

    def log_message(self, fmt, *args):
        sys.stderr.write("[%s] %s\n" % (datetime.datetime.now().strftime("%H:%M:%S"), fmt % args))

    def _send(self, code, obj, ctype="application/json; charset=utf-8"):
        data = obj if isinstance(obj, bytes) else json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _send_html(self, code, body):
        self._send(code, body.encode("utf-8"), "text/html; charset=utf-8")

    def _log_headers(self):
        keys = [
            "Authorization",
            "source",
            "remix-userid",
            "remix-userkey",
            "Cookie",
            "ANDROID-APP-LANGUAGE",
            "ANDROID-APP-VERSION",
            "appversion",
            "ANDROID-OS-VERSION",
            "ANDROID-MOBILE-VERSION",
            "User-Agent",
        ]
        sys.stderr.write(
            "      headers: "
            + "; ".join(f"{k}={self.headers.get(k)}" for k in keys if self.headers.get(k))
            + "\n"
        )

    def _form(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n).decode("utf-8") if n else ""
        return {k: v[0] for k, v in parse_qs(raw).items()}

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        qs = self.path.split("?", 1)[1] if "?" in self.path else ""
        query = parse_qs(qs)
        page = 1
        if "page" in query:
            try:
                page = max(1, int(query["page"][0]))
            except ValueError:
                page = 1
        self._log_headers()

        if path == "/eapi/info/ok":
            return self._send(200, dict(success=1))
        if path == "/eapi/info/domains":
            port = self.server.server_port
            return self._send(
                200,
                dict(
                    success=1,
                    domains=[
                        dict(
                            domain=f"127.0.0.1:{port}",
                            isRedirector=False,
                            contentAvailable=True,
                        )
                    ],
                ),
            )
        if path == "/eapi/info":
            return self._send(
                200, dict(success=1, banner=None, articles="120000", books="10000000")
            )
        if path == "/eapi/book/most-popular":
            return self._send(
                200,
                dict(
                    success=1,
                    books=[slim(b) for b in BOOKS],
                    pagination=pagination(page, len(BOOKS)),
                ),
            )
        if path == "/eapi/book/recently":
            return self._send(
                200,
                dict(
                    success=1,
                    books=[slim(b) for b in reversed(BOOKS)],
                    pagination=pagination(page, len(BOOKS)),
                ),
            )
        if path == "/eapi/user/book/recommended":
            return self._send(
                200,
                dict(
                    success=1,
                    books=[slim(b) for b in BOOKS[:2]],
                    pagination=pagination(page, 2),
                ),
            )
        if path == "/eapi/user/profile":
            return self._send(200, dict(success=1, user=USER))
        if path == "/eapi/user/book/saved":
            books = [public_book(b) for b in BOOKS if b["id"] in SAVED]
            return self._send(
                200, dict(success=1, books=books, pagination=pagination(page, len(books)))
            )
        if path == "/eapi/user/book/downloaded":
            return self._send(
                200,
                dict(success=1, books=[public_book(BOOKS[0])], pagination=pagination(page, 1)),
            )
        m = re.match(r"^/eapi/user/book/(\d+)/(save|unsave|delete)$", path)
        if m:
            bid, act = int(m.group(1)), m.group(2)
            if act == "save":
                SAVED.add(bid)
            else:
                SAVED.discard(bid)
            return self._send(200, dict(success=1))
        m = re.match(r"^/eapi/user/book/(\d+)$", path)
        if m:
            return self._send(200, dict(success=1))
        m = re.match(r"^/eapi/book/(\d+)/([a-z0-9]+)/formats$", path)
        if m:
            b = book_by_id(int(m.group(1)))
            if b is None:
                return self._send(404, dict(success=0, error="book not found"))
            return self._send(
                200,
                dict(
                    success=1,
                    books=[
                        dict(
                            id=b["id"],
                            hash=b["hash"],
                            extension="epub" if b["extension"] == "epub" else "pdf",
                            filesize=b["filesize"],
                            filesizeString=b["filesizeString"],
                        ),
                        dict(
                            id=b["id"],
                            hash=b["hash"],
                            extension="mobi",
                            filesize=b["filesize"],
                            filesizeString=b["filesizeString"],
                        ),
                    ],
                ),
            )
        m = re.match(r"^/eapi/book/(\d+)/([a-z0-9]+)/file$", path)
        if m:
            b = book_by_id(int(m.group(1)))
            if b is None:
                return self._send(404, dict(success=0, error="book not found"))
            ext = b["extension"]
            port = self.server.server_port
            return self._send(
                200,
                dict(
                    success=1,
                    file=dict(
                        downloadLink=f"http://127.0.0.1:{port}/files/{b['id']}.{ext}",
                        description=b["title"],
                        extension=ext,
                        allowDownload=True,
                    ),
                ),
            )
        m = re.match(r"^/eapi/book/(\d+)/([a-z0-9]+)$", path)
        if m:
            b = book_by_id(int(m.group(1)))
            if b is None:
                return self._send(404, dict(success=0, error="book not found"))
            return self._send(200, dict(success=1, book=public_book(b)))
        if path in ("/categories", "/categories/"):
            return self._send_html(200, render_categories_html())
        m = re.match(r"^/category/(\d+)(?:/.*)?$", path)
        if m:
            cat_id = int(m.group(1))
            cat = find_category(cat_id)
            if cat is None:
                return self._send_html(
                    200,
                    "<!DOCTYPE html><html><head><title>Page not found</title></head>"
                    "<body><h1>Page not found</h1></body></html>",
                )
            language = ""
            if "languages[0]" in query:
                language = query["languages[0]"][0]
            elif "languages[]" in query:
                language = query["languages[]"][0]
            return self._send_html(200, render_category_books_html(cat, language=language, page=page))
        if path.startswith("/files/"):
            return self._send(200, make_epub(), "application/epub+zip")
        if path.startswith("/mock/covers/"):
            m_cov = re.search(r"/mock/covers/(\w+)", path)
            key = m_cov.group(1) if m_cov else "1"
            return self._send(200, COVER_PNGS.get(key, DEFAULT_COVER_PNG), "image/png")
        return self._send(404, dict(success=0, error="not found: " + path))

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        self._log_headers()
        form = self._form()
        if path == "/eapi/user/login":
            if form.get("email") and form.get("password"):
                return self._send(200, dict(success=1, user=USER))
            return self._send(401, dict(success=0, error="Invalid email or password"))
        if path == "/eapi/book/search":
            msg = (form.get("message") or "").strip()
            msg_low = msg.lower()
            msg_isbn = normalize_isbn(msg)
            books = []
            for b in BOOKS:
                if (
                    msg == ""
                    or msg_low in b["title"].lower()
                    or msg_low in b["author"].lower()
                    or (msg_isbn and msg_isbn in normalize_isbn(b.get("isbn", "")))
                ):
                    books.append(public_book(b))
            page = int(form.get("page") or 1)
            return self._send(
                200, dict(success=1, books=books, pagination=pagination(page, len(books)))
            )
        return self._send(404, dict(success=0, error="not found: " + path))


def book_by_id(bid):
    for b in BOOKS:
        if b["id"] == bid:
            return b
    return None


def make_epub():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr(
            "META-INF/container.xml",
            '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',
        )
        z.writestr(
            "OEBPS/content.opf",
            '<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Mock Book</dc:title>'
            '<dc:identifier id="id">mock-1</dc:identifier><dc:language>en</dc:language></metadata>'
            '<manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>'
            '<spine><itemref idref="c1"/></spine></package>',
        )
        z.writestr(
            "OEBPS/c1.xhtml",
            "<html><body><h1>Mock Book</h1><p>ZLibClone mock file.</p></body></html>",
        )
    return buf.getvalue()


if __name__ == "__main__":
    srv = ThreadingHTTPServer(("0.0.0.0", PORT), H)
    print(f"ZLibClone mock server listening on {BASE}  (Ctrl+C 停止)")
    srv.serve_forever()
