import random, uuid, subprocess, bcrypt, datetime as dt
R = random.Random(20240601)
def mysql(sql, inp=None):
    p = subprocess.run(["docker","exec","-i","kilogram-mysql","mysql","-uroot","-padmin","--default-character-set=utf8mb4","-N","-B","kilogram_db","-e",sql] if inp is None else
        ["docker","exec","-i","kilogram-mysql","mysql","-uroot","-padmin","--default-character-set=utf8mb4","kilogram_db"],
        input=inp, capture_output=True, text=True, encoding="utf-8")
    if p.returncode: raise SystemExit(p.stderr)
    return p.stdout
existing = set(mysql("select username from users where username regexp '^user[0-9]+$'").split())
PW = bcrypt.hashpw(b"123456", bcrypt.gensalt(10, prefix=b"2a")).decode()
ho = ["Nguyễn","Trần","Lê","Phạm","Hoàng","Vũ","Đặng","Bùi","Đỗ","Ngô"]
mid_m = ["Văn","Minh","Quốc","Đức","Hữu","Gia"]; mid_f = ["Thị","Ngọc","Thu","Khánh","Mai","Bảo"]
ten_m = ["Anh","Bình","Cường","Dũng","Hải","Hùng","Khoa","Long","Nam","Phúc","Quân","Tuấn"]
ten_f = ["Lan","Linh","Hà","Hương","Trang","Thảo","Vy","My","Ngân","Yến","Phương","Chi"]
intl_m = ["James Carter","Liam Johnson","Noah Smith","Lucas Martin","Ethan Brown","Mateo García","Hiro Tanaka","Jin Park","Oliver Wilson","Daniel Kim"]
intl_f = ["Emma Davis","Olivia Moore","Sophia Lee","Mia Anderson","Isabella Rossi","Yuki Sato","Hana Choi","Chloe Dubois","Ava Miller","Lena Schmidt"]
bios = ["Coffee first, everything else later ☕","Chụp ảnh cho vui 📷","Du lịch và khám phá 🌏","Foodie | Hà Nội","Sống chậm, yêu thương nhiều hơn","Dev by day, gamer by night","Gym • Sách • Nhạc","Mèo là cuộc sống 🐱","Wanderlust. Sunsets. Good vibes.","Sài Gòn mãi đỉnh","Just sharing little moments","Nature lover 🌿","Học, học nữa, học mãi","Music keeps me going 🎧","Cooking experiments every weekend",""]
caps = ["Chiều nay trời đẹp quá ☀️","Cuối tuần chill cùng bạn bè","Good morning everyone!","Món này ngon xỉu luôn 😋","Một chút bình yên giữa phố","Throwback to last summer","Nothing beats a quiet Sunday","Mới khám phá quán cà phê cực xinh","Hoàng hôn hôm nay tuyệt vời","Work hard, play harder","Weekend vibes 🌿","Lần đầu thử món này, 10 điểm!","Đi đâu cũng được miễn là có bạn","Golden hour never disappoints","Trời mưa nhưng lòng vui","New day, new goals 💪","Cảm ơn vì tất cả những khoảnh khắc này","Small moments, big memories","Phố cổ buổi sáng sớm","Sunset by the sea 🌅","Cà phê sáng và một cuốn sách","Quick getaway, totally worth it","Hôm nay mình nấu ăn!","Dạo phố cùng team","Found this hidden gem today"]
now = dt.datetime(2026,11,11,18,0,0)
def ts(t): return t.strftime("%Y-%m-%d %H:%M:%S")
def q(s): return "'" + s.replace("\\","\\\\").replace("'","\'") + "'"
out = ["START TRANSACTION;"]
nu=npo=nim=0; counts=[]
for n in range(1,101):
    un=f"user{n}"
    gender = R.choice("mf")
    if R.random()<0.7:
        name = f"{R.choice(ho)} {R.choice(mid_m if gender=='m' else mid_f)} {R.choice(ten_m if gender=='m' else ten_f)}"
    else: name = R.choice(intl_m if gender=='m' else intl_f)
    created = now - dt.timedelta(days=R.uniform(7,365))
    age = R.randint(16,70); dob = (now - dt.timedelta(days=age*365.25+R.randint(0,360))).date()
    if un in existing: continue
    uid=str(uuid.UUID(int=R.getrandbits(128),version=4))
    av=f"https://randomuser.me/api/portraits/{'men' if gender=='m' else 'women'}/{R.randint(0,99)}.jpg"
    out.append("INSERT INTO users (id,username,password,display_name,avatar_url,avatar_public_id,bio,dob,num_of_followers,num_of_following,is_active,created_at,updated_at) VALUES (%s);" %
        ",".join([q(uid),q(un),q(PW),q(name),q(av),q(f"seed/avatar_{un}"),q(R.choice(bios)),q(str(dob)),"0","0","1",q(ts(created)),q(ts(created))]))
    nu+=1; k=R.randint(0,10); counts.append(k)
    span=(now-created).total_seconds()
    for p in range(k):
        pid=str(uuid.UUID(int=R.getrandbits(128),version=4))
        pc=created+dt.timedelta(seconds=R.uniform(3600,max(3601,span)))
        if pc>now: pc=now-dt.timedelta(minutes=5)
        out.append("INSERT INTO posts (id,user_id,content,like_count,comment_count,created_at,updated_at) VALUES (%s);" %
            ",".join([q(pid),q(uid),q(R.choice(caps)),"0","0",q(ts(pc)),q(ts(pc))])); npo+=1
        for i in range(R.randint(1,3)):
            s=f"kg-{un}-{p}-{i}-{R.randint(0,10**6)}"
            out.append("INSERT INTO post_images (id,post_id,image_url,public_id,display_order,created_at) VALUES (%s);" %
                ",".join([q(str(uuid.UUID(int=R.getrandbits(128),version=4))),q(pid),q(f"https://picsum.photos/seed/{s}/1080/1080"),q(f"seed/{s}"),str(i),q(ts(pc))])); nim+=1
out.append("COMMIT;")
if nu: mysql(None, "\n".join(out))
print("users",nu,"posts",npo,"images",nim,"min/max posts",min(counts,default=0),max(counts,default=0))
