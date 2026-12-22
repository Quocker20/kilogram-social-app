"""Generate docs/openapi.json from the endpoint table below and check it against the controllers.

Run from the repository root:  python reports/gen_openapi.py
"""
import json
import pathlib
import re

S, I, B = {"type": "string"}, {"type": "integer"}, {"type": "boolean"}
DT = {"type": "string", "format": "date-time"}


def ref(name):
    return {"$ref": f"#/components/schemas/{name}"}


def arr(item):
    return {"type": "array", "items": item}


def obj(props, required=()):
    out = {"type": "object", "properties": props}
    if required:
        out["required"] = list(required)
    return out


def page(name):
    return obj({"content": arr(ref(name)), "number": I, "size": I, "first": B, "last": B})


def text(low=None, high=None):
    out = dict(S)
    if low is not None:
        out["minLength"] = low
    if high is not None:
        out["maxLength"] = high
    return out


FILE = {"type": "string", "format": "binary"}
SCHEMAS = {
    "User": obj({"id": S, "username": S, "displayName": S, "avatarUrl": S, "bio": S, "numOfFollowers": I,
                 "numOfFollowing": I, "createdAt": DT, "isFollowing": B}),
    "Auth": obj({"accessToken": S, "tokenType": S, "user": ref("User")}),
    "PostImage": obj({"id": S, "imageUrl": S, "displayOrder": I}),
    "Post": obj({"id": S, "content": S, "likeCount": I, "commentCount": I, "createdAt": DT, "updatedAt": DT,
                 "isLikedByMe": B, "author": ref("User"), "images": arr(ref("PostImage"))}),
    "Comment": obj({"id": S, "content": S, "createdAt": DT, "updatedAt": DT, "author": ref("User")}),
    "Notification": obj({"id": S, "type": {"type": "string", "enum": ["NEW_POST", "LIKE", "COMMENT"]},
                         "actorUsername": S, "actorDisplayName": S, "actorAvatarUrl": S, "message": S,
                         "postId": S, "postThumbnailUrl": S, "isRead": B, "createdAt": DT}),
    "Conversation": obj({"id": S, "partnerId": S, "partnerUsername": S, "partnerDisplayName": S,
                         "partnerAvatarUrl": S, "lastMessage": S, "lastMessageAt": DT}),
    "Message": obj({"id": I, "conversationId": S, "senderId": S, "content": S, "createdAt": DT}),
    "Error": obj({"timestamp": DT, "status": I, "error": S, "message": S}),
}

PAGE = lambda size: [("page", "query", {"type": "integer", "minimum": 0, "default": 0}),
                     ("size", "query", {"type": "integer", "minimum": 1, "maximum": 50, "default": size})]
JSON = "application/json"
FORM = "multipart/form-data"

# (method, path, tag, summary, query/extra params, request body, success code, response schema)
E = [
    ("post", "/api/users/register", "User", "Đăng ký", [], (JSON, obj({"username": text(3, 30), "password": text(6), "displayName": text(1, 50), "dob": {"type": "string", "format": "date"}}, ["username", "password", "displayName", "dob"])), 201, ref("User")),
    ("post", "/api/users/login", "User", "Đăng nhập", [], (JSON, obj({"username": S, "password": S}, ["username", "password"])), 200, ref("Auth")),
    ("get", "/api/users/suggestions", "User", "Gợi ý người nên theo dõi", [], None, 200, arr(ref("User"))),
    ("get", "/api/users/search", "User", "Tìm người dùng", [("q", "query", text(high=50))], None, 200, arr(ref("User"))),
    ("get", "/api/users/{username}", "User", "Hồ sơ người dùng", [], None, 200, ref("User")),
    ("get", "/api/users/{username}/followers", "User", "Danh sách người theo dõi", PAGE(20), None, 200, page("User")),
    ("get", "/api/users/{username}/following", "User", "Danh sách đang theo dõi", PAGE(20), None, 200, page("User")),
    ("put", "/api/users/me", "User", "Sửa hồ sơ", [], (FORM, obj({"data": obj({"displayName": text(2, 50), "bio": text(high=150), "avatarUrl": S}), "avatar": FILE}, ["data"])), 200, ref("User")),
    ("put", "/api/users/password", "User", "Đổi mật khẩu, thu hồi token cũ", [], (JSON, obj({"oldPassword": S, "newPassword": text(6, 50)}, ["oldPassword", "newPassword"])), 200, ref("Auth")),
    ("put", "/api/users/me/deactivate", "User", "Vô hiệu hóa tài khoản", [], None, 200, S),
    ("post", "/api/users/{username}/follow", "User", "Theo dõi hoặc bỏ theo dõi", [], None, 200, {"type": "object", "additionalProperties": B}),
    ("post", "/api/posts", "Post", "Đăng bài", [], (FORM, obj({"content": text(high=2200), "images": arr(FILE)})), 201, ref("Post")),
    ("get", "/api/posts/{postId}", "Post", "Chi tiết bài", [], None, 200, ref("Post")),
    ("put", "/api/posts/{postId}", "Post", "Sửa bài (chủ bài)", [], (FORM, obj({"content": text(high=2200), "retainedImageIds": arr(S), "newImages": arr(FILE)})), 200, ref("Post")),
    ("delete", "/api/posts/{postId}", "Post", "Xóa bài (chủ bài)", [], None, 200, S),
    ("get", "/api/posts/users/{username}", "Post", "Bài của một người dùng", PAGE(10), None, 200, page("Post")),
    ("get", "/api/posts/feed", "Post", "Bảng tin", PAGE(10), None, 200, page("Post")),
    ("get", "/api/posts/explore", "Post", "Khám phá (gợi ý)", [("limit", "query", {"type": "integer", "minimum": 1, "maximum": 50, "default": 20})], None, 200, arr(ref("Post"))),
    ("post", "/api/posts/explore/recommended", "Post", "Lấy bài theo danh sách ID", [], (JSON, {"type": "array", "maxItems": 100, "items": S}), 200, arr(ref("Post"))),
    ("post", "/api/posts/{postId}/likes", "Like", "Thích bài", [], None, 200, S),
    ("delete", "/api/posts/{postId}/likes", "Like", "Bỏ thích", [], None, 200, S),
    ("get", "/api/posts/{postId}/likes", "Like", "Người đã thích", PAGE(20), None, 200, page("User")),
    ("post", "/api/posts/{postId}/comments", "Comment", "Bình luận", [], (JSON, obj({"content": text(1, 1000)}, ["content"])), 201, ref("Comment")),
    ("get", "/api/posts/{postId}/comments", "Comment", "Danh sách bình luận", PAGE(10), None, 200, page("Comment")),
    ("put", "/api/comments/{commentId}", "Comment", "Sửa bình luận", [], (JSON, obj({"content": text(1, 1000)}, ["content"])), 200, ref("Comment")),
    ("delete", "/api/comments/{commentId}", "Comment", "Xóa bình luận", [], None, 200, S),
    ("get", "/api/chat/conversations", "Chat", "Danh sách hội thoại", PAGE(15), None, 200, page("Conversation")),
    ("get", "/api/chat/conversations/{conversationId}/messages", "Chat", "Tin nhắn của hội thoại", PAGE(30), None, 200, page("Message")),
    ("post", "/api/chat/send", "Chat", "Gửi tin nhắn", [], (JSON, obj({"receiverId": S, "content": text(1)}, ["receiverId", "content"])), 200, ref("Message")),
    ("get", "/api/chat/conversations/with/{partnerUsername}", "Chat", "Hội thoại với một người", [], None, 200, ref("Conversation")),
    ("get", "/api/notifications", "Notification", "Danh sách thông báo", PAGE(20), None, 200, page("Notification")),
    ("get", "/api/notifications/unread-count", "Notification", "Số thông báo chưa đọc", [], None, 200, I),
    ("put", "/api/notifications/mark-all-read", "Notification", "Đánh dấu đã đọc tất cả", [], None, 200, None),
    ("get", "/api/v1/recommend/explore", "AI (nội bộ)", "Danh sách ID bài gợi ý", [("user_id", "query", S), ("limit", "query", {"type": "integer", "maximum": 100, "default": 20})], None, 200, obj({"postIds": arr(S)})),
]
PUBLIC = {"/api/users/register", "/api/users/login"}


def build():
    paths = {}
    for method, path, tag, summary, params, body, code, result in E:
        names = [(n, "path", S) for n in re.findall(r"{(\w+)}", path)] + params
        op = {"tags": [tag], "summary": summary,
              "operationId": method + "".join(p.title() for p in re.findall(r"\w+", path)),
              "parameters": [{"name": n, "in": where, "required": where == "path" or n == "user_id", "schema": sch}
                             for n, where, sch in names]}
        if body:
            op["requestBody"] = {"required": True, "content": {body[0]: {"schema": body[1]}}}
        ok = {"description": "Thành công"}
        if result:
            ok["content"] = {JSON: {"schema": result}}
        op["responses"] = {str(code): ok, "4XX": {"description": "Lỗi phía client",
                                                  "content": {JSON: {"schema": ref("Error")}}}}
        if tag.startswith("AI"):
            op["security"] = [{"internalToken": []}]
            op["servers"] = [{"url": "http://127.0.0.1:8001"}]
        elif path in PUBLIC:
            op["security"] = []
        paths.setdefault(path, {})[method] = op
    return {"openapi": "3.0.3", "info": {"title": "Kilogram API", "version": "1.0.0"},
            "servers": [{"url": "http://localhost:8080"}], "security": [{"bearer": []}], "paths": paths,
            "components": {"schemas": SCHEMAS, "securitySchemes": {
                "bearer": {"type": "http", "scheme": "bearer", "bearerFormat": "JWT"},
                "internalToken": {"type": "apiKey", "in": "header", "name": "X-Internal-Token"}}}}


def controller_endpoints():
    found = set()
    root = pathlib.Path("backend-core/src/main/java/com/kilogram/backendcore/controller")
    for source in root.glob("*.java"):
        code = source.read_text(encoding="utf-8")
        base = re.search(r'@RequestMapping\("([^"]+)"\)', code).group(1)
        for verb, args in re.findall(r"@(Get|Post|Put|Delete)Mapping(\([^)]*\))?", code):
            sub = re.search(r'"(/[^"]*)"', args or "")
            found.add((verb.lower(), base + (sub.group(1) if sub else "")))
    return found


if __name__ == "__main__":
    documented = {(e[0], e[1]) for e in E if not e[2].startswith("AI")}
    actual = controller_endpoints()
    assert documented == actual, f"missing={actual - documented} extra={documented - actual}"
    pathlib.Path("docs/openapi.json").write_text(json.dumps(build(), ensure_ascii=False, indent=2) + "\n",
                                                 encoding="utf-8")
    print(f"docs/openapi.json: {len(actual)} backend endpoints + {len(E) - len(actual)} AI endpoint")
