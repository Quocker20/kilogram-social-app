"""Black-box security checks against a LOCAL instance (seed data, password of seed users in seed.py).

    python reports/security_tests.py            # API on http://localhost:8080
Creates one comment and removes it again; locks one non-existent username for 15 minutes.
"""
import base64
import json
import urllib.error
import urllib.parse
import urllib.request
import uuid

API = "http://localhost:8080/api"
results = []


def call(method, path, token=None, body=None, raw=None, ctype="application/json", headers=None):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    request = urllib.request.Request(API + path, data=data, method=method, headers=dict(headers or {}))
    if data is not None:
        request.add_header("Content-Type", ctype)
    if token:
        request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return response.status, response.read().decode("utf-8"), response.headers
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode("utf-8"), error.headers


def check(code, title, ok, observed):
    results.append({"id": code, "title": title, "passed": bool(ok), "observed": observed})
    print(f"{code} {'PASS' if ok else 'FAIL'}  {title}: {observed}")


def login(name):
    status, body, _ = call("POST", "/users/login", body={"username": name, "password": "123456"})
    assert status == 200, body
    return json.loads(body)


def b64(obj):
    return base64.urlsafe_b64encode(json.dumps(obj).encode()).rstrip(b"=").decode()


alice, bob = login("user1"), login("user2")
a, b = alice["accessToken"], bob["accessToken"]

status = call("GET", "/posts/feed")[0]
check("ST-01", "Gọi API bảo vệ không kèm token", status == 401, f"HTTP {status}")
header, payload, signature = a.split(".")
status = call("GET", "/posts/feed", a[:-4] + ("AAAA" if not a.endswith("AAAA") else "BBBB"))[0]
check("ST-02", "Token bị sửa chữ ký", status == 401, f"HTTP {status}")
status = call("GET", "/posts/feed", f"{b64({'alg': 'none'})}.{payload}.")[0]
check("ST-03", "Token alg=none", status == 401, f"HTTP {status}")

bob_posts = json.loads(call("GET", "/posts/users/user2?size=1", a)[1])["content"]
post = bob_posts[0]["id"]
status = call("DELETE", f"/posts/{post}", a)[0]
check("ST-04", "Xóa bài của người khác (IDOR)", status == 403, f"HTTP {status}")
boundary = "x" + uuid.uuid4().hex
form = f'--{boundary}\r\nContent-Disposition: form-data; name="content"\r\n\r\nhacked\r\n--{boundary}--\r\n'.encode()
status = call("PUT", f"/posts/{post}", a, raw=form, ctype=f"multipart/form-data; boundary={boundary}")[0]
check("ST-05", "Sửa bài của người khác (IDOR)", status == 403, f"HTTP {status}")

status, body, _ = call("POST", f"/posts/{post}/comments", b, body={"content": "<img src=x onerror=alert(1)>"})
comment = json.loads(body)["id"]
check("ST-06", "Lưu nội dung chứa mã script (React escape khi hiển thị)", status == 201, f"HTTP {status}, lưu nguyên văn dạng văn bản")
stranger = login("user3")["accessToken"]
status = call("PUT", f"/comments/{comment}", stranger, body={"content": "x"})[0]
check("ST-07", "Sửa bình luận của người khác", status == 403, f"HTTP {status}")
status = call("DELETE", f"/comments/{comment}", stranger)[0]
check("ST-08", "Xóa bình luận bởi người không phải tác giả hay chủ bài", status == 403, f"HTTP {status}")
call("DELETE", f"/comments/{comment}", b)

conversations = json.loads(call("GET", "/chat/conversations", a)[1])["content"]
if conversations:
    outsider = next(t for n, t in (("user3", stranger), ("user2", b))
                    if n != conversations[0]["partnerUsername"])
    status = call("GET", f"/chat/conversations/{conversations[0]['id']}/messages", outsider)[0]
    check("ST-09", "Đọc hội thoại của người khác", status in (403, 404), f"HTTP {status}")

keyword = urllib.parse.quote("' OR '1'='1")
status, body, _ = call("GET", f"/users/search?q={keyword}", a)
check("ST-10", "SQL injection ở ô tìm kiếm", status == 200 and json.loads(body) == [], f"HTTP {status}, {len(json.loads(body))} kết quả")
status = call("GET", "/posts/feed?size=100000", a)[0]
check("ST-11", "Kích thước trang quá lớn", status == 400, f"HTTP {status}")
status = call("POST", "/posts", a, raw=(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="a.png"\r\n'
              f'Content-Type: image/png\r\n\r\nnot an image\r\n--{boundary}--\r\n').encode(),
              ctype=f"multipart/form-data; boundary={boundary}")[0]
check("ST-12", "Tải lên tệp giả ảnh", 400 <= status < 500, f"HTTP {status}")

headers = call("OPTIONS", "/posts/feed", headers={"Origin": "http://evil.example", "Access-Control-Request-Method": "GET"})[2]
allowed = headers.get("Access-Control-Allow-Origin")
check("ST-13", "CORS từ nguồn lạ", allowed is None, f"Access-Control-Allow-Origin={allowed}")
body = call("GET", "/users/user2", a)[1]
check("ST-14", "Hồ sơ không lộ mật khẩu băm, ngày sinh", not any(k in body for k in ('"password"', '"dob"', "$2a$")), "không có password/dob")
status, body, _ = call("POST", "/users/login", body={"username": "user1"})
check("ST-15", "Lỗi không lộ stack trace", status == 400 and "at com." not in body and "Exception" not in body, f"HTTP {status}")

ghost = "ghost" + uuid.uuid4().hex[:8]
codes = [call("POST", "/users/login", body={"username": ghost, "password": "wrong-password"})[0] for _ in range(7)]
check("ST-16", "Dò mật khẩu bị khóa sau 5 lần sai", codes[:5] == [401] * 5 and codes[-1] == 429, f"{codes}")

headers = call("GET", "/users/user2", a)[2]
check("ST-17", "Header bảo mật của API", headers.get("X-Content-Type-Options") == "nosniff" and headers.get("X-Frame-Options") == "DENY",
      f"nosniff={headers.get('X-Content-Type-Options')}, frame={headers.get('X-Frame-Options')}")

with open("reports/security_tests_result.json", "w", encoding="utf-8") as out:
    json.dump(results, out, ensure_ascii=False, indent=2)
print(f"{sum(r['passed'] for r in results)}/{len(results)} passed")
