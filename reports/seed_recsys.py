"""Seed recent posts and interactions with topical preferences (local demo database only).

Every user likes 1-2 of 5 topics and mostly interacts with posts of those topics, so the
collaborative-filtering step has a signal to learn. All data is synthetic.
Run from the repository root while the `kilogram-mysql` container is up.
"""
import datetime as dt
import random
import subprocess
import uuid

R = random.Random(20261223)
TOPICS = {
    "food": ["Món này ngon xỉu luôn 😋", "Hôm nay mình nấu ăn!", "Cà phê sáng và bánh ngọt", "Quán quen đầu ngõ"],
    "travel": ["Sunset by the sea 🌅", "Phố cổ buổi sáng sớm", "Quick getaway, totally worth it", "Đường đèo mùa này đẹp"],
    "pets": ["Boss nhà mình hôm nay 🐱", "Cún con ngủ quên", "Ai cứu tôi khỏi con mèo này", "Good boy of the day 🐶"],
    "sport": ["Chạy 5km xong rồi 💪", "Leg day, no excuses", "Trận cầu tối nay cháy quá", "Morning ride 🚴"],
    "tech": ["Góc làm việc mới", "Debug xuyên đêm", "Bàn phím mới về", "Ship it 🚀"],
}
COMMENTS = ["Đẹp quá!", "Thích ghê", "Nice shot 👏", "Cho mình xin địa chỉ với", "Love this", "Xịn thật"]


def mysql(sql):
    p = subprocess.run(
        ["docker", "exec", "-i", "kilogram-mysql", "sh", "-c",
         'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4 -N -B kilogram_db'],
        input=sql, capture_output=True, text=True, encoding="utf-8")
    if p.returncode:
        raise SystemExit(p.stderr)
    return p.stdout


def new_id():
    return str(uuid.UUID(int=R.getrandbits(128), version=4))


def q(value):
    return "'" + str(value).replace("\\", "\\\\").replace("'", "''") + "'"


def ts(moment):
    return q(moment.strftime("%Y-%m-%d %H:%M:%S"))


def main():
    if mysql("select count(*) from post_images where public_id like 'seed2/%';").strip() != "0":
        raise SystemExit("Already seeded.")
    now = dt.datetime.now(dt.timezone.utc).replace(tzinfo=None, microsecond=0)
    users = mysql("select id from users where is_active=1 order by username;").split()
    names = list(TOPICS)
    taste = {u: R.sample(names, R.choice([1, 2])) for u in users}
    out, posts = ["START TRANSACTION;"], []
    for i in range(400):
        author = R.choice(users)
        topic = R.choice(taste[author])
        pid, at = new_id(), now - dt.timedelta(seconds=R.randint(3600, 28 * 86400))
        posts.append((pid, topic, at, author))
        out.append(f"INSERT INTO posts (id,user_id,content,like_count,comment_count,created_at,updated_at) VALUES "
                   f"({q(pid)},{q(author)},{q(R.choice(TOPICS[topic]))},0,0,{ts(at)},{ts(at)});")
        key = f"seed2/{topic}-{i}"
        out.append(f"INSERT INTO post_images (id,post_id,image_url,public_id,display_order,created_at) VALUES "
                   f"({q(new_id())},{q(pid)},{q(f'https://picsum.photos/seed/kg2-{topic}-{i}/1080/1080')},{q(key)},0,{ts(at)});")
    liked = set(tuple(line.split("\t")) for line in mysql("select post_id,user_id from likes;").splitlines())
    for user in users:
        mine = [p for p in posts if p[1] in taste[user] and p[3] != user]
        other = [p for p in posts if p[1] not in taste[user] and p[3] != user]
        picked = R.sample(mine, min(len(mine), R.randint(20, 45))) + R.sample(other, R.randint(1, 5))
        for pid, _, created, _ in picked:
            if (pid, user) in liked:
                continue
            at = created + dt.timedelta(seconds=R.randint(1, max(2, int((now - created).total_seconds()))))
            out.append(f"INSERT INTO likes (post_id,user_id,created_at) VALUES ({q(pid)},{q(user)},{ts(at)});")
            out.append(f"INSERT INTO user_interactions (user_id,post_id,interaction_type,created_at) VALUES "
                       f"({q(user)},{q(pid)},'LIKE',{ts(at)});")
            if R.random() < 0.15:
                out.append(f"INSERT INTO comments (id,post_id,user_id,content,created_at,updated_at) VALUES "
                           f"({q(new_id())},{q(pid)},{q(user)},{q(R.choice(COMMENTS))},{ts(at)},{ts(at)});")
                out.append(f"INSERT INTO user_interactions (user_id,post_id,interaction_type,created_at) VALUES "
                           f"({q(user)},{q(pid)},'COMMENT',{ts(at)});")
        for target in R.sample([u for u in users if u != user], R.randint(5, 15)):
            out.append(f"INSERT IGNORE INTO follows (follower_id,following_id,created_at) VALUES "
                       f"({q(user)},{q(target)},{ts(now - dt.timedelta(days=R.randint(1, 60)))});")
    # Recompute the denormalised counters from the source tables.
    out += [
        "UPDATE posts p SET like_count=(SELECT COUNT(*) FROM likes l WHERE l.post_id=p.id),"
        " comment_count=(SELECT COUNT(*) FROM comments c WHERE c.post_id=p.id), updated_at=p.updated_at;",
        "UPDATE users u SET num_of_followers=(SELECT COUNT(*) FROM follows f WHERE f.following_id=u.id),"
        " num_of_following=(SELECT COUNT(*) FROM follows f WHERE f.follower_id=u.id);",
        "COMMIT;",
    ]
    mysql("\n".join(out))
    print(mysql("select (select count(*) from posts),(select count(*) from likes),(select count(*) from comments),"
                "(select count(*) from follows),(select count(*) from user_interactions);"))


if __name__ == "__main__":
    main()
