# Nghiên cứu nâng cấp recsys Kilogram: Graph CF (LightGCL/LightGCN/...) + Trending/Hybrid

## 0. Hiện trạng (đọc từ code)
- `ai-service/ml_pipeline.py`: `TruncatedSVD(n_components<=20)` trên ma trận user x post (CSR), dữ liệu = bảng `user_interactions` 30 ngày gần nhất. Điểm: COMMENT +5, LIKE +3, UNLIKE -3, DELETE_COMMENT -5; cộng dồn theo (user, post), chỉ giữ net > 0. **Không có time-decay**, không dùng follow.
- Model giữ trong RAM (`model_data`), retrain khi startup + cron 01:00 hằng ngày (APScheduler). Chấm điểm: `0.5*CF + 0.5*trending` (min-max trong tập candidate); user lạ (không có trong `user_index`) -> 100% trending. Trending hiện tại = `(likes + 2*comments - 1)/(age_h+2)^1.8` dùng `posts.like_count/comment_count` (tổng lifetime).
- Candidate (`ai-service/main.py`, `/api/v1/recommend/explore`): 1000 post mới nhất, user active, loại post của người đang follow, loại post đã tương tác. Tức đây là **Explore**; feed following nằm ở backend Java.
- Schema (MySQL, `backend-core/src/main/resources/database/v4_final_database.sql`): `user_interactions(id, user_id, post_id, interaction_type ENUM('LIKE','UNLIKE','COMMENT','DELETE_COMMENT'), created_at)`, index `post_id`, `created_at`, `(user_id, interaction_type)`. (v2 có 'VIEW' nhưng v4 final không có -> chưa có tín hiệu view/dwell/impression.) `posts(id,user_id,content,like_count,comment_count,created_at)` idx `(user_id, created_at DESC)`; `follows(follower_id, following_id, created_at)` idx `following_id`; `likes(post_id,user_id,created_at)`; `comments(post_id,user_id,...)`; `users(num_of_followers, is_active,...)`; `post_images`, `notifications`.
- Điểm yếu chính: (a) SVD chỉ biết post có tương tác trong 30 ngày -> **post mới có CF=0** (item cold-start); (b) user mới = 100% trending, không dùng follow; (c) không time-decay/diversity/exploration; (d) ô trống = 0 -> thiên lệch popularity; (e) vòng for Python tính dot product.

## 1. Các paper graph-CF
| Mô hình | Ý chính | Tham chiếu |
|---|---|---|
| **LightGCN** | Bỏ biến đổi phi tuyến + weight matrix của NGCF; embedding user/item = tổ hợp (trung bình) các lớp lan truyền trên đồ thị nhị phân chuẩn hoá `D^-1/2 A D^-1/2`; loss BPR. Tham số học chỉ là embedding ban đầu. | He et al., "LightGCN: Simplifying and Powering Graph Convolution Network for Recommendation", SIGIR 2020. arXiv:2002.02126 |
| **LightGCL** | Contrastive learning nhưng **không** augment ngẫu nhiên (drop edge/node làm mất cấu trúc, thêm nhiễu). View thứ hai dựng bằng **SVD rút gọn rank q của ma trận kề chuẩn hoá** `A ≈ U_q S_q V_q^T`; lan truyền trên view SVD, InfoNCE giữa view gốc và view SVD (+ BPR). Cải thiện long-tail/sparsity, chống nhiễu, dùng randomized SVD nên rẻ. | Cai et al., "LightGCL: Simple Yet Effective Graph Contrastive Learning for Recommendation", ICLR 2023. arXiv:2302.08191 (code: HKUDS/LightGCL) |
| **SimGCL / XSimGCL** | Bỏ graph augmentation; chỉ thêm nhiễu đồng nhất vào embedding mỗi lớp để tạo view; XSimGCL dùng một lần forward (cross-layer contrast) -> rất nhanh. | Yu et al., "Are Graph Augmentations Necessary? Simple Graph Contrastive Learning for Recommendation", SIGIR 2022. arXiv:2112.08679; Yu et al., "XSimGCL: Towards Extremely Simple Graph Contrastive Learning for Recommendation", TKDE 2023. arXiv:2209.02544 |
| **UltraGCN** | Bỏ message passing: xấp xỉ giới hạn vô hạn lớp bằng **constraint loss** (user-item + item-item graph), train như MF -> nhanh hơn LightGCN rất nhiều, dễ gắn thêm cạnh phụ (vd. follow). | Mao et al., "UltraGCN: Ultra Simplification of Graph Convolutional Networks for Recommendation", CIKM 2021. arXiv:2110.15114 |
| (tham khảo) PinSage | GNN web-scale dùng **feature nội dung** để giải cold-start item. | Ying et al., "Graph Convolutional Neural Networks for Web-Scale Recommender Systems", KDD 2018. arXiv:1806.01973 |
| (nền) NGCF | Tiền thân LightGCN. | Wang et al., "Neural Graph Collaborative Filtering", SIGIR 2019. arXiv:1905.08108 |

Ghi chú: các mô hình trên là CF thuần (chỉ id user/item) nên **không giải quyết cold-start item**; cần feature (author, text, ảnh) hoặc heuristic ngoài mô hình. (Số liệu arXiv/venue nêu theo hiểu biết của tôi, chưa tra lại online; nên kiểm tra nhanh trước khi trích dẫn chính thức.)

## 2. Xây đồ thị từ dữ liệu Kilogram
**Cạnh user-post (bipartite)**, trọng số `w(u,p) = Σ_events type_weight * 0.5^(age_days / half_life)`:
- LIKE +3, COMMENT +5 (giữ như hiện tại); UNLIKE / DELETE_COMMENT trừ. Tốt hơn: lấy trạng thái cuối từ `likes` + `comments` (đã là trạng thái hiện hành) thay vì cộng/trừ log. Cắt `w>0`, rồi `log1p(w)` hoặc clip để user "spam" không lấn át. half_life gợi ý 7–14 ngày, cửa sổ 30–60 ngày.
- Nếu sau này có VIEW/dwell: trọng số nhỏ (0.5–1), tín hiệu phụ.
- Chuẩn hoá `D^-1/2 A D^-1/2` (LightGCN/LightGCL) giảm thiên lệch post phổ biến.
- Negative sampling cho BPR: ưu tiên post cùng khoảng thời gian đăng (tránh model học "post mới = âm").

**Cạnh user-user (follow)**: `follows` có hướng. Cách tích hợp: (a) thêm khối user-user vào ma trận kề lớn `[[S_follow B],[B^T 0]]` với trọng số nhỏ ~0.3–0.5; (b) kiểu UltraGCN: constraint loss user-user; (c) nhẹ nhất: không đưa vào GNN mà thêm làm feature/nguồn candidate ở tầng hybrid. Cạnh follow giúp **user mới** (follow lúc onboarding nhưng chưa like gì) có embedding -> giảm cold-start user.
**Cạnh post-author**: nối post -> author để post mới thừa hưởng embedding từ author (`e_post_new ≈ e_author` hoặc trung bình embedding các post gần đây của author). Đây là fix rẻ và hiệu quả nhất cho item cold-start trong stack hiện tại.

## 3. Mức phù hợp (fit) với Kilogram
- **Quy mô**: dữ liệu rất nhỏ (AUTO_INCREMENT của user_interactions trong dump ~508). Với <1e5 cạnh, LightGCN/LightGCL train full-batch CPU trong giây–phút, nhưng **lợi ích so với SVD cũng nhỏ** khi dữ liệu quá thưa/ít. Graph-CF chỉ vượt trội rõ khi có hàng chục nghìn user và hàng trăm nghìn tương tác. Cần đo trước khi đầu tư (Pha 0).
- **LightGCL là bước nâng cấp tự nhiên**: code đã có truncated SVD (chưa chuẩn hoá) với `n_components=20`. LightGCL dùng chính SVD rank-q của ma trận **đã chuẩn hoá** làm view đối chiếu. Lộ trình: giữ `scipy.sparse` + SVD hiện tại -> chuẩn hoá `D^-1/2 A D^-1/2` -> chuyển PyTorch, L=2 lớp LightGCN, loss `BPR + λ1·InfoNCE(main vs SVD-view) + λ2·L2`. Phần SVD hiện có được dùng lại làm view thứ hai (không cần augmentation ngẫu nhiên). Chi phí thêm: phụ thuộc PyTorch (CPU đủ) và `randomized_svd`/`svds`.
- **Chi phí train**: O(|E|·d·L) mỗi epoch, thường 50–200 epoch; |E|=1e6, d=64: vài phút GPU, ~10–30 phút CPU. UltraGCN/XSimGCL rẻ hơn. Retrain nightly (như cron 01:00) là đủ; chưa cần online learning.
- **Incremental**: GCN không có incremental thật. Thực dụng: (1) retrain full hằng ngày (warm-start từ checkpoint); (2) **fold-in tại serving**: user mới/ít tương tác -> embedding = trung bình embedding các post vừa tương tác + followee; post mới -> embedding từ author.
- **Serving**: precompute `user_emb`, `post_emb` (d=32–64) sau mỗi lần train; điểm = dot product. Với ~1000 candidate, numpy matmul là đủ (vector hoá thay vòng for hiện tại). Khi số post lớn: FAISS/hnswlib trong ai-service. Lưu embedding: giữ RAM trong ai-service (như hiện tại) + snapshot `.npy` ra volume để khỏi retrain khi startup; Redis chỉ cần khi chạy nhiều replica.
- **Stack**: kiến trúc hiện tại (Spring Boot gọi FastAPI) vốn là sidecar, giữ nguyên. Train + serve ở Python; Java cache kết quả (Redis, TTL 1–5 phút) và lọc lại (xoá post/block). Không cần DJL/ONNX trong Java.
- **Rủi ro**: over-engineering khi data nhỏ; chỉ có LIKE/COMMENT (không có impression/view) nên không biết "đã hiển thị nhưng bỏ qua" -> negative kém chất lượng, đánh giá offline bị bias.

## 4. Hybrid, fallback, cold-start
Kiến trúc: **Candidate generation (nhiều nguồn) -> Scoring/blend -> Re-ranking**.

Nguồn candidate (hợp nhất, dedupe):
1. **Trending theo cửa sổ thời gian** (SQL dưới) — cho mọi user, nền tảng cho cold-start.
2. **Personalized CF** (SVD hiện tại -> LightGCL sau): top-N theo dot product.
3. **Popular-among-followees / 2-hop**: post mà người mình follow vừa like/comment (social proof).
4. **Author affinity**: post mới của author mà user đã tương tác nhiều (kể cả chưa follow), join `user_interactions` với `posts`.
5. **Follow-graph posts**: feed following (đã có ở feed chính; trong Explore thì loại như hiện tại).
6. **Exploration slot**: 1–2 vị trí trong top-20 cho post rất mới (<2h, ít tương tác), ưu tiên author có `num_of_followers` cao hoặc ngẫu nhiên có kiểm soát (epsilon-greedy / Thompson sampling trên like-rate); vừa cho post mới cơ hội, vừa tạo dữ liệu cho CF.

Cold-start:
- **User mới**: trending + popular-among-followees (nếu đã follow) + onboarding (gợi ý account theo `num_of_followers` / tác giả của post trending). Sau 3–5 tương tác thì fold-in embedding. Thay `alpha=1.0` cứng bằng hàm liên tục theo số tương tác, ví dụ `alpha = clip(1 - n/20, 0.2, 1.0)`.
- **Post mới**: CF=0 hiện tại -> dùng embedding author + freshness boost + exploration slot; trending dùng smoothing (Bayesian/prior) để post ít like không bị chôn.

Re-ranking: loại post đã thấy/đã tương tác (hiện `NOT IN` + GROUP BY trong SQL -> nặng khi lớn; nên đưa vào bảng/Redis "seen"), **diversity** (tối đa 2 post/author trong top-20; MMR theo embedding), freshness decay, lọc inactive/block. Blend bằng rank (RRF - Reciprocal Rank Fusion) thay vì min-max trong tập candidate (min-max nhạy outlier và bất ổn với tập nhỏ).

### SQL trending (MySQL 8, tên bảng/cột thật)
Điểm = Σ(trọng số loại tương tác × decay theo tuổi tương tác) / (tuổi_post_giờ + 2)^gravity. UNLIKE/DELETE_COMMENT trừ trực tiếp.
```sql
-- Trending 24h (đổi INTERVAL cho cửa sổ 7 ngày)
SELECT p.id,
       SUM(
         CASE ui.interaction_type
           WHEN 'COMMENT'        THEN  5
           WHEN 'LIKE'           THEN  3
           WHEN 'UNLIKE'         THEN -3
           WHEN 'DELETE_COMMENT' THEN -5
           ELSE 0
         END
         * EXP(-TIMESTAMPDIFF(MINUTE, ui.created_at, NOW()) / (60*12))   -- decay theo tuổi tương tác
       )
       / POW(TIMESTAMPDIFF(HOUR, p.created_at, NOW()) + 2, 1.5)          AS trending_score
FROM user_interactions ui
JOIN posts p ON p.id = ui.post_id
JOIN users u ON u.id = p.user_id AND u.is_active = 1
WHERE ui.created_at >= NOW() - INTERVAL 24 HOUR
  AND p.created_at  >= NOW() - INTERVAL 7 DAY
  AND ui.user_id <> p.user_id                    -- bỏ tự like/comment
GROUP BY p.id, p.created_at
HAVING trending_score > 0
ORDER BY trending_score DESC
LIMIT 200;
```
Lưu ý: có thể thêm `COUNT(DISTINCT ui.user_id)` để chống một người spam; filter dùng `idx_created_at` sẵn có; nếu chậm thì materialize vào bảng `trending_posts` hoặc Redis ZSET mỗi 1–5 phút (APScheduler đã có). Bản hiện tại dùng `posts.like_count/comment_count` là tổng lifetime nên không phản ánh "đang hot".

Popular-among-followees:
```sql
SELECT ui.post_id,
       SUM(CASE ui.interaction_type WHEN 'COMMENT' THEN 5 WHEN 'LIKE' THEN 3 ELSE 0 END) AS social_score
FROM follows f
JOIN user_interactions ui ON ui.user_id = f.following_id
                         AND ui.interaction_type IN ('LIKE','COMMENT')
                         AND ui.created_at >= NOW() - INTERVAL 3 DAY
WHERE f.follower_id = :user_id
GROUP BY ui.post_id
ORDER BY social_score DESC
LIMIT 100;
```

## 5. Khuyến nghị và lộ trình
**Pha 0 (ngay, ~1–2 ngày, không đổi kiến trúc):**
- Dựng **bộ đánh giá offline** (dưới) và khôi phục/ghi log impression + VIEW nếu được (v4 hiện không có VIEW).
- Time-decay cho trọng số tương tác; trạng thái cuối từ `likes`/`comments`; `log1p`.
- Trending thật sự theo cửa sổ (SQL trên) thay vì `like_count` lifetime; vector hoá dot product.
- Thay `alpha` cố định bằng hàm theo số tương tác của user; thêm exploration/freshness cho post mới; diversity (<=2 post/author); thêm candidate popular-among-followees và author affinity; blend bằng RRF.
**Pha 1 (vài ngày – 1 tuần):** thay SVD thuần bằng **LightGCN**, hoặc thẳng **LightGCL** (tận dụng SVD rank-q đã có); thêm cạnh follow nhẹ + cạnh post-author cho cold-start; snapshot embedding ra file; cache Redis phía Java. Chỉ làm nếu offline eval cho thấy thắng baseline (SVD + trending); nếu data còn nhỏ thì dừng ở Pha 0.
**Pha 2 (khi scale hoặc có feature):** content embedding (text qua sentence-transformer, ảnh qua CLIP) / two-tower cho post mới; ANN (FAISS/hnswlib); XSimGCL/UltraGCN nếu cần nhanh; learning-to-rank (LightGBM) trên feature (CF score, trending, social, freshness, author affinity); A/B online.

**Đánh giá**: time-based split (train đến ngày T, validation T..T+1d, test kế tiếp; **không** random split để tránh leak). Metric: Recall@K, NDCG@K (K=10, 20), HitRate@K, MRR; thêm coverage, tỉ lệ post mới (<24h) trong top-K, số author unique (diversity), novelty. Báo cáo riêng cho user cold (<5 tương tác) vs warm, post mới vs cũ. Baseline bắt buộc: Trending-only, Popularity, SVD hiện tại; chỉ nhận mô hình mới nếu thắng ổn định trên cùng split (nhiều seed). Online: CTR/like-rate, dwell, retention (cần log impression).
