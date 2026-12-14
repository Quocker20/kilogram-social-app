# Fix plan - CRITICAL + HIGH (C1-C4, H1-H5)

Nguon: reports/backend-review.md. Quy trinh moi WP: (1) viet test -> chay, xac nhan DO (dung ly do), (2) sua code -> XANH, (3) `./mvnw test` toan bo + compile, khong regression.
Viet tat: `bc/` = backend-core/src/main/java/com/kilogram/backendcore/ ; `bt/` = backend-core/src/test/java/com/kilogram/backendcore/ ; `ai/` = ai-service/.

## 1. Tooling (da kiem tra 2026-11-18)
- `cd backend-core && ./mvnw -o -q test-compile` -> EXIT 0 OFFLINE (JDK 25, target 21; chi canh bao Unsafe tu lombok). Chay offline duoc.
- Trong ~/.m2 DA CO (4.0.3): `spring-boot-starter-webmvc-test`, `spring-boot-starter-data-jpa-test`, `spring-boot-security-test`, mockito 5.20.0, byte-buddy 1.17.8. CHUA CO: H2 (2.4.240), Caffeine, testcontainers-mysql -> can mang.
- Boot 4 luu y: `@WebMvcTest` nam o module `spring-boot-webmvc-test` (package `org.springframework.boot.webmvc.test.autoconfigure`) -> phai them `spring-boot-starter-webmvc-test` (test scope). `@MockBean` da bi bo -> dung `@MockitoBean` (`org.springframework.test.context.bean.override.mockito`).
- Chien luoc test: uu tien (a) Mockito unit test cho service/filter/interceptor; (b) `@WebMvcTest` + `@MockitoBean` service cho validation/HTTP status (khong can MySQL/Redis/Cloudinary). Native query (INSERT IGNORE...) va race that su: IT gated `@EnabledIfEnvironmentVariable(named="IT_MYSQL", matches="true")` chay voi docker `kilogram-mysql` (DB rieng `kilogram_test`, nap v4 + v5 SQL). Khong dung H2 (khac dialect MySQL, khong co offline).
- `BackendCoreApplicationTests` (@SpringBootTest) can MySQL + env -> gate bang `@EnabledIfEnvironmentVariable(named="DB_HOST", matches=".+")` de `./mvnw test` chay sach offline.
- Neu Mockito loi "Java 25 not supported": them surefire `<argLine>-Dnet.bytebuddy.experimental=true -XX:+EnableDynamicAgentLoading</argLine>`.
- Python: `python 3.11` co fastapi + pytest, THIEU httpx (TestClient). Tao venv: `python -m venv ai-service/.venv && ai-service/.venv/Scripts/pip install -r ai-service/requirements.txt -r ai-service/requirements-dev.txt` (can mang; requirements-dev: pytest, httpx). TestClient KHONG dung `with` -> lifespan (train model) khong chay.

## 2. Quyet dinh hanh vi (mo phong Instagram)
- Deactivate: moi JWT/WS hien co mat hieu luc ngay (401); noi dung an (query da loc isActive). Post cua user deactivate -> 404 khi xem/like/comment/list likers/comments.
- Dang nhap lai vao tai khoan deactivate -> GIU reactivation (Instagram cho phep kich hoat lai bang dang nhap) NHUNG chi qua `/login` voi mat khau dung va khong bi lockout; JWT/WS cu KHONG bao gio tu kich hoat. Token cu van chet (tokenVersion da tang khi deactivate).
- Doi mat khau: vo hieu moi phien khac (tokenVersion++), tra token moi cho phien hien tai.
- Brute-force: 5 lan sai/username/15 phut -> khoa username 15 phut; 20 lan sai/IP/15 phut. Tra 429 + `Retry-After`, message chung "Too many login attempts. Please try again later."; sai mat khau va username khong ton tai deu "Invalid username or password" (dem ca username khong ton tai -> khong lo enumeration). Kiem tra lockout TRUOC bcrypt. Policy mat khau giu min 6 (= Instagram, = frontend Register.tsx:42) -> khong vo contract.
- Phan trang: page>=0, 1<=size<=50 (frontend dung 10/15/20/30), explore limit<=50, ids<=100, search top 20. Vuot -> 400 (khong clamp im lang). Cursor/keyset la P1 (ngoai pham vi, giu contract page/size).
- Like/follow idempotent: like 2 lan = no-op (khong 500, khong dem doi, khong thong bao doi); unlike khi chua like = no-op. Toggle follow giu (frontend dung `POST /users/{u}/follow` -> `{isFollowing}`) nhung atomic.
- Ma loi: 404 tai nguyen khong ton tai/an, 403 sua/xoa cua nguoi khac, 409 trung lap/xung dot, 429 lockout, 400 validation, 500 chung (khong lo message noi bo).
- Anh: upload moi TRUOC (ngoai tx) -> commit DB (tx ngan) -> xoa anh cu SAU commit (async, best-effort); loi bat ky truoc commit -> xoa anh vua upload (compensation), anh cu nguyen ven.
- Thong bao: tao + day WS SAU commit, async; fan-out theo chunk tx rieng.

## 3. Work packages, file ownership, thu tu
WP-0 (tuan tu, lam truoc, 1 agent) -> A, B, C, D, E, F song song (moi agent 1 git worktree nhanh tu commit WP-0) -> tich hop.
File dung chung chia theo METHOD (khong reformat, khong doi import ngoai can thiet):
- `bc/service/impl/UserServiceImpl.java`: A = loginUser, changePassword, deactivateAccount ; B = searchUsers ; C = updateProfile ; D = toggleFollow, getUserProfile (doi exception).
- `bc/controller/UserController.java`: A = loginUser, changePassword ; B = annotation tham so (followers/following/search) + @Validated-free.
- `bc/service/UserService.java`: A (doi chu ky login/changePassword); B (them tham so neu can - tranh, giu nguyen).
Thu tu merge: WP-0 -> F -> B -> A -> E -> D -> C (E truoc D vi D phat event ma E lang nghe). Sau MOI merge: `./mvnw -o test`.

### WP-0 Nen tang (owner: pom.xml, GlobalExceptionHandler, exception/*, repository/*, entity/User.java, application.yml, AsyncConfig, event/NotificationRequestedEvent, test support)
1. pom.xml: them `spring-boot-starter-webmvc-test` (test). (Tuy chon `spring-boot-starter-data-jpa-test` cho IT.) Kiem `./mvnw -o test-compile`.
2. `bc/exception/`: `NotFoundException`, `ForbiddenException`, `TooManyRequestsException(long retryAfterSeconds)` (extends RuntimeException).
3. `GlobalExceptionHandler` them: NotFound->404, Forbidden->403, TooManyRequests->429 + header Retry-After, `DataIntegrityViolationException`->409 "Resource conflict", `HandlerMethodValidationException`/`ConstraintViolationException`/`MethodArgumentTypeMismatchException`/`MissingServletRequestParameterException`->400 (giu shape ErrorResponse, validationErrors theo ten param), `MaxUploadSizeExceededException`->413, `Exception` catch-all: neu `ex instanceof org.springframework.web.ErrorResponse er` thi dung `er.getStatusCode()` (giu 404/405/400 cua Spring MVC), con lai 500 message "Internal server error". KHONG extend ResponseEntityExceptionHandler (xung dot handler MethodArgumentNotValid hien co).
4. Repository (them, KHONG xoa method cu de cac WP compile doc lap):
   - LikeRepository: `@Modifying @Query(nativeQuery=true, "INSERT IGNORE INTO likes(post_id,user_id,created_at) VALUES(:postId,:userId,NOW())") int insertIgnore(..)`; `@Modifying int deleteLike(postId,userId)` (JPQL delete tra int).
   - FollowRepository: `int insertIgnore(followerId, followingId)` (native), `int deleteFollow(followerId, followingId)`, `boolean existsByFollowerIdAndFollowingId`, `Slice<String> findActiveFollowerIdsByFollowingId(String followingId, String afterId, Pageable)` (keyset: `f.follower.id > :afterId ORDER BY f.follower.id`).
   - PostRepository: `boolean existsActiveById(id)` (`SELECT COUNT(p)>0 ... p.user.isActive=true`), `Optional<Post> findActiveById(id)`, `List<Post> findRecentPopular(LocalDateTime since, Pageable)` (fallback explore: user active, ORDER BY likeCount DESC, createdAt DESC).
   - UserRepository: `List<User> searchActiveUsersByKeyword(String kw, Pageable)`, `@Modifying int incrementTokenVersion(String userId)`.
5. `entity/User.java`: `@Column(name="token_version", nullable=false) @Builder.Default private int tokenVersion = 0;` + `backend-core/src/main/resources/database/v5_security_hardening.sql`: `ALTER TABLE users ADD COLUMN token_version INT NOT NULL DEFAULT 0;` (ddl-auto=none -> PHAI chay tay truoc khi start app: `docker exec -i kilogram-mysql mysql -u<user> -p kilogram_db < v5_security_hardening.sql`).
6. application.yml (moi key co default de dev chay ngay): `app.ai-service.url: ${AI_SERVICE_URL:http://localhost:8001}`, `.token: ${AI_SERVICE_TOKEN:}`, `.connect-timeout-ms: 500`, `.read-timeout-ms: 2000`; `app.security.login.max-failures-per-user: 5`, `.max-failures-per-ip: 20`, `.window-minutes: 15`, `.lock-minutes: 15`; `spring.data.redis.password: ${REDIS_PASSWORD:}`.
7. AsyncConfig: them bean `imageCleanupExecutor` (core 2, max 4, queue 1000). Giu `notificationExecutor`.
8. `bc/event/NotificationRequestedEvent(String actorUsername, String recipientUsername, NotificationType type, String postId)`.
9. Test support: `backend-core/src/test/resources/application-test.yml` (gia tri gia: jwt secret 64 ky tu, cloudinary dummy, ai url) + gate BackendCoreApplicationTests.
Test truoc (bt/exception/GlobalExceptionHandlerTest, standalone MockMvc voi controller gia): NotFound->404 `$.status==404`; Forbidden->403; DataIntegrityViolation->409; RuntimeException("secret sql")->500 va body KHONG chua "secret sql"; GET method sai ->405 (khong thanh 500); JSON hong ->400. Do truoc fix: class/handler chua ton tai (compile fail), RuntimeException hien la 500 nhung lo default body.

### WP-A Bao mat phien + login (C2, H4) - owner: bc/security/*, config/SecurityConfig, config/WebSocketAuthInterceptor, UserServiceImpl{loginUser,changePassword,deactivateAccount}, UserController{login,changePassword}, UserService (2 chu ky)
Thay doi:
- `JwtTokenProvider`: build Key 1 lan (@PostConstruct); `generateToken(String username, int tokenVersion)` them claim `tv`; `Optional<Claims> parse(token)`; `int getTokenVersion(claims)` (thieu claim -> 0 => token cu sau deploy van dung neu user tv=0).
- MOI `security/JwtAuthenticator`: `Optional<UsernamePasswordAuthenticationToken> authenticate(String token)` = parse -> loadUser -> reject neu `!isEnabled()` hoac `tv != user.tokenVersion`. Dung chung cho filter + WS.
- `JwtAuthenticationFilter`: dung JwtAuthenticator; khong set auth khi reject.
- `SecurityConfig`: `exceptionHandling(e -> e.authenticationEntryPoint(<401 JSON ErrorResponse>))` (frontend lib/axios.ts chi xu ly 401 -> logout). `.accessDeniedHandler` 403 JSON.
- `deactivateAccount`: isActive=false + `incrementTokenVersion`. `changePassword`: luu hash + tokenVersion++ -> tra `AuthResponse`/`{message, accessToken}` (frontend KHONG goi /users/password -> doi body an toan). Controller tra JSON.
- MOI `security/LoginAttemptService` (ConcurrentHashMap + `java.time.Clock` inject, don dep lazy khi truy cap + gioi han size 100k; ghi chu: neu scale nhieu instance -> chuyen Redis INCR/EXPIRE). API: `checkAllowed(username, ip)` nem TooManyRequests; `onFailure(username, ip)`; `onSuccess(username)`. Key username lowercase.
- `loginUser(LoginRequest, String clientIp)`: checkAllowed -> authenticate -> catch AuthenticationException: onFailure + rethrow -> onSuccess -> token voi user.tokenVersion. Controller lay `request.getRemoteAddr()` (khong tin X-Forwarded-For).
- `ReactivatingAuthenticationProvider`: giu reactivation (quyet dinh muc 2), khong doi.
- `WebSocketAuthInterceptor`: CONNECT thieu/sai token hoac user disabled/tv lech -> `throw new MessagingException("Unauthorized")`; SUBSCRIBE: yeu cau `accessor.getUser()!=null` va destination bat dau `/user/` (frontend chi sub `/user/topic/messages`, `/user/topic/notifications`); SEND toi `/app/**` can user.
Test viet truoc (do -> xanh):
- bt/security/JwtTokenProviderTest: token co claim tv=3 -> getTokenVersion==3 (do: chua co API); token khong tv -> 0.
- bt/security/JwtAuthenticationFilterTest (MockHttpServletRequest + MockFilterChain, mock userDetails): user active tv khop -> SecurityContext co auth; user isActive=false -> null (DO hien tai: filter set auth); token tv=0, user tv=1 -> null (DO); filterChain luon duoc goi.
- bt/service/UserServiceAuthTest (Mockito): changePassword -> verify incrementTokenVersion(userId) + response accessToken co tv moi (DO); deactivate -> incrementTokenVersion (DO); login khi LoginAttemptService nem 429 -> authenticationManager KHONG duoc goi (DO); BadCredentials -> onFailure goi va exception lan ra; thanh cong -> onSuccess.
- bt/security/LoginAttemptServiceTest (Clock co dinh/tien): 4 lan sai -> cho phep, lan 5 -> khoa; sau 15p -> mo; onSuccess reset; username khong ton tai cung bi khoa (khong enumeration); IP 20 lan sai qua nhieu username -> khoa IP.
- bt/security/ReactivatingAuthenticationProviderTest (guard): mat khau dung + inactive -> active=true; mat khau sai -> khong reactivate.
- bt/config/WebSocketAuthInterceptorTest: CONNECT khong header -> MessagingException (DO: hien tra message); CONNECT token user disabled -> exception (DO); SUBSCRIBE `/topic/x` -> exception (DO); SUBSCRIBE `/user/topic/notifications` co user -> pass.
- bt/security/SecurityEntryPointTest (@WebMvcTest(PostController) + @Import(SecurityConfig, JwtAuthenticationFilter...) + @MockitoBean): GET /api/posts/feed khong token -> 401 JSON `$.status==401` (DO neu hien tra 403 - xac nhan khi chay).

### WP-B Validation tham so (C4) - owner: tat ca controller/*.java (tru 2 method UserController cua A), UserServiceImpl.searchUsers
- Annotation tham so (built-in method validation Spring 7, KHONG them @Validated o class de tranh validate 2 lan): `@Min(0) int page`, `@Min(1) @Max(50) int size` cho PostController(users/{u}, feed), UserController(followers, following), LikeController, CommentController, NotificationController, ChatController(conversations, messages). Explore `@Min(1) @Max(50) limit`. `/explore/recommended`: `@RequestBody @Size(max=100) List<@NotBlank String>`. Search: `@RequestParam("q") @Size(max=50) String`; service dung `searchActiveUsersByKeyword(kw, PageRequest.of(0,20))`. Giu nguyen ten tham so + default.
Test truoc: bt/controller/PaginationValidationTest (@WebMvcTest tung controller, @AutoConfigureMockMvc(addFilters=false), @MockitoBean service + JwtTokenProvider + CustomUserDetailsService, `.principal(() -> "alice")`), @ParameterizedTest qua danh sach endpoint:
- `size=100000000` -> 400 + `$.status==400`, service `never()` (DO: hien 200 va goi service);
- `size=51` -> 400; `size=50` -> 200; `page=-1` -> 400; `size=abc` -> 400 (khong 500);
- khong tham so -> 200 va service nhan default (0,10)/(0,20)/(0,15)/(0,30) (guard contract);
- explore `limit=51` -> 400; recommended 101 ids -> 400, 100 ids -> 200; search q 51 ky tu -> 400.
- bt/service/UserSearchTest: searchUsers goi repo voi Pageable size 20 (DO: goi ban khong Pageable).

### WP-C Anh/Cloudinary + AI call (C3, H1) - owner: PostServiceImpl, UserServiceImpl.updateProfile, config/RestTemplateConfig, MOI service/ImageCleanupService(+impl), MOI service/ai/AiRecommendationClient
- PostServiceImpl: bo `@Transactional` o createPost/updatePost/deletePost/getExploreFeed; inject `TransactionTemplate` (Boot auto-config). Luong update: (1) tx readOnly: load post (NotFound neu khong co/an), check owner (Forbidden), check retainedIds la tap con anh cua post (400), check tong 1..10 -> (2) upload anh moi NGOAI tx, gom `newPublicIds` -> (3) `transactionTemplate.execute`: load lai, ap thay doi, save, gom `removedPublicIds` -> (4) thanh cong: `imageCleanupService.deleteAsync(removedPublicIds)`; exception o (2)/(3): `deleteAsync(newPublicIds)` roi rethrow. createPost: validate -> upload -> tx save + publish PostCreatedEvent (trong tx de AFTER_COMMIT van chay) -> loi thi xoa upload. deletePost: tx xoa -> sau commit deleteAsync anh. Ownership dung ForbiddenException, khong ton tai NotFoundException.
- updateProfile (avatar): validate -> upload moi ngoai tx -> tx luu url/publicId moi -> sau commit xoa avatar cu; loi -> xoa avatar moi.
- ImageCleanupServiceImpl: `@Async("imageCleanupExecutor") deleteAsync(Collection<String>)`, try/catch tung id, log warn.
- AiRecommendationClient: URL `app.ai-service.url` + `UriComponentsBuilder` (encode user_id), header `X-Internal-Token` neu token co; circuit breaker nhe (3 loi lien tiep -> bo qua AI 30s); tra `Optional<List<String>>`.
- RestTemplateConfig: `SimpleClientHttpRequestFactory` connect 500ms / read 2000ms tu properties.
- getExploreFeed: lay userId (khong tx) -> goi AI (khong tx) -> hydrate trong `transactionTemplate` readOnly (CHU Y: goi noi bo `getRecommendedPosts` bi self-invocation, khong co tx -> LazyInitializationException vi open-in-view=false); AI loi/rong -> fallback `findRecentPopular(now-7d, limit)` loai bai cua chinh user.
Test truoc (bt/service/PostServiceImageFlowTest, Mockito; TransactionTemplate that boc `mock(PlatformTransactionManager)` de mo phong commit loi bang `doThrow().when(ptm).commit(any())`):
- updatePost thay anh: InOrder `imageService.uploadImage` -> `ptm.commit` -> `imageCleanupService.deleteAsync([old])` (DO: hien deleteImage(old) truoc upload);
- upload loi -> khong xoa anh cu, khong commit (DO);
- commit loi -> deleteAsync([newId]) va KHONG xoa old (DO);
- upload xay ra truoc `ptm.getTransaction` cua tx ghi (khong giu connection khi goi HTTP) (DO);
- tong >10 hoac 0 -> 400, khong goi imageService (guard); retainedId khong thuoc post -> 400 (DO);
- createPost save loi -> deleteAsync(uploaded) (DO); deletePost -> deleteAsync sau commit, commit loi -> khong xoa (DO);
- updatePost/deletePost nguoi khac -> ForbiddenException, khong goi Cloudinary (DO: IllegalState->409); post khong ton tai -> NotFoundException (DO).
- bt/service/AvatarUpdateFlowTest: upload moi truoc, xoa cu sau commit; upload loi -> avatar cu giu nguyen, khong deleteImage (DO).
- bt/service/ExploreFeedTest: `MockRestServiceServer` expect URL tu property + header X-Internal-Token (DO: hardcode localhost, khong header); AI 500 -> tra fallback khong rong (DO: List.of()); 3 loi -> lan 4 khong goi server (DO); reflection: getExploreFeed khong co @Transactional (DO).
- bt/config/RestTemplateTimeoutTest: `com.sun.net.httpserver.HttpServer` sleep 5s -> goi qua bean RestTemplate nem ResourceAccessException trong < 3s (DO: treo 5s).

### WP-D Like/Follow/Comment idempotent + ma loi (H2, H3) - owner: LikeServiceImpl, CommentServiceImpl, UserServiceImpl{toggleFollow,getUserProfile}
- likePost: `existsActiveById` false -> NotFound; `insertIgnore`==1 -> incrementLikeCount + logInteraction + publish `NotificationRequestedEvent`; ==0 -> no-op. unlikePost: post khong ton tai -> NotFound; `deleteLike`==1 -> decrement + log UNLIKE; ==0 no-op. getPostLikers: NotFound.
- Comment: create -> `existsActiveById` else NotFound; publish NotificationRequestedEvent (bo goi notificationService truc tiep); delete/update: khong co -> NotFound, khong phai owner -> Forbidden; getPostComments -> NotFound khi post khong ton tai/an.
- toggleFollow: self -> 400 (giu); target khong ton tai/inactive -> NotFound; `deleteFollow`==1 -> decrement 2 counter, return false; else `insertIgnore`==1 -> increment, return true; ==0 (race) -> return true khong dem. Thay `RuntimeException` trong getPopularUserSuggestions -> NotFound.
Test truoc (bt/service/LikeServiceImplTest, CommentServiceImplTest, FollowToggleTest - Mockito):
- like 2 lan (insertIgnore 1 roi 0) -> incrementLikeCount 1 lan, event 1 lan (DO: code dung existsBy/save, insertIgnore khong goi);
- like khi insertIgnore 0 -> khong exception, khong increment (DO);
- unlike khi deleteLike 0 -> decrementLikeCount never (DO: exists mock true -> decrement);
- like post khong ton tai/tac gia inactive -> NotFoundException, likeRepository khong goi (DO: RuntimeException/van ghi);
- comment post inactive -> NotFound (DO); delete comment nguoi khac -> Forbidden (DO: RuntimeException->500); update comment nguoi khac -> Forbidden; comment khong co -> NotFound;
- createComment/likePost KHONG goi `notificationService.createAndSend` ma publish event (DO);
- toggleFollow 3 nhanh tren (DO); target khong ton tai -> NotFound (DO: IllegalArgument->400).
- IT gated (IT_MYSQL): 2 thread like cung luc (CountDownLatch) -> 1 row, like_count==1; 2 thread unlike -> like_count giam 1; 2 thread follow -> num_of_followers==1.

### WP-E Notification async/chunk (H5) - owner: NotificationServiceImpl, NotificationService, listener/*, MOI service/impl/NotificationBatchWriter, MOI listener/NotificationRequestedListener
- `NotificationRequestedListener`: `@Async("notificationExecutor") @TransactionalEventListener(AFTER_COMMIT)` -> `notificationService.createAndSend(...)`.
- `createAndSend`: @Transactional; push WS dang ky `TransactionSynchronization.afterCommit` (khong push truoc commit); dung `getReferenceById` cho post.
- `notifyFollowers`: BO @Transactional; tinh 1 lan actorId/displayName/thumbnail; vong keyset `findActiveFollowerIdsByFollowingId(authorId, afterId, PageRequest.of(0,500))`; moi chunk goi `NotificationBatchWriter.writeChunk(...)` (bean rieng, `@Transactional(propagation=REQUIRES_NEW)`, `saveAll` voi `getReferenceById`); chunk loi -> log, tiep chunk sau; sau khi chunk commit -> push WS tung follower (payload dung san). (Them `hibernate.jdbc.batch_size` la P10, khong bat buoc.)
Test truoc (bt/service/NotificationFanoutTest, Mockito):
- 1200 follower -> writeChunk goi 3 lan (500/500/200) (DO: hien createAndSend 1200 lan, khong co writer);
- chunk 2 nem exception -> chunk 3 van chay, khong exception lan ra (DO: tx chung rollback-only);
- reflection: `NotificationServiceImpl.notifyFollowers` khong co @Transactional; `NotificationBatchWriter.writeChunk` co REQUIRES_NEW (DO);
- createAndSend trong `TransactionSynchronizationManager.initSynchronization()` -> messagingTemplate never truoc khi goi afterCommit(), goi 1 lan sau (DO: push ngay);
- listener: annotation AFTER_COMMIT + @Async (DO: class chua co); actor==recipient -> khong luu (guard).

### WP-F ai-service + compose + secrets (C1) - owner: ai/database.py, ai/main.py, MOI ai/config.py, ai/requirements-dev.txt, ai/tests/*, docker-compose.yml, MOI .env.example, .gitignore (chi them dong)
- `ai/config.py` (pydantic-settings, `env_file=("../.env", ".env")`): `ai_database_url` BAT BUOC (khong default), `ai_service_token: str = ""`, `ai_host: str = "127.0.0.1"`, `ai_port: int = 8001`, `ai_reload: bool = False`.
- database.py: dung settings, xoa URL hardcode. main.py: dependency `require_internal_token` (`hmac.compare_digest` header `X-Internal-Token`; token rong -> cho qua + log warning 1 lan (dev); co token -> 401 neu sai); `uvicorn.run(host=settings.ai_host, reload=settings.ai_reload)`.
- docker-compose.yml: `MYSQL_ROOT_PASSWORD: ${DB_PASSWORD:?DB_PASSWORD is required}`; ports `"127.0.0.1:3306:3306"`, `"127.0.0.1:6379:6379"`; redis `command: ["sh","-c","exec redis-server ${REDIS_PASSWORD:+--requirepass $REDIS_PASSWORD}"]` (khong dat -> dev nhu cu).
- `.env.example` (khong gia tri that): DB_*, REDIS_HOST/PORT/PASSWORD, JWT_*, CLOUDINARY_*, AI_SERVICE_URL, AI_SERVICE_TOKEN, AI_DATABASE_URL=mysql+mysqlconnector://kilogram_ai:<pwd>@localhost:3306/kilogram_db. `.gitignore`: them `!.env.example`, `.venv/` (file dang co sua local chua commit -> chi append).
- Viec TAY cho user (khong tu dong): doi mat khau root MySQL da lo; tao user doc: `CREATE USER 'kilogram_ai'@'%' IDENTIFIED BY '...'; GRANT SELECT ON kilogram_db.* TO 'kilogram_ai'@'%';`; khong rewrite git history (password cu coi nhu lo -> phai rotate).
Test truoc (pytest, ai/tests/, conftest set env bang monkeypatch roi `importlib.reload(config)`):
- test_config: thieu AI_DATABASE_URL -> ValidationError (DO: hien hardcode); URL lay tu env; default host 127.0.0.1, reload False (DO).
- test_no_hardcoded_secret: doc source database.py/main.py khong chua "root:admin" (DO).
- test_api_auth (TestClient, override get_db, monkeypatch ml_pipeline.get_recommendations): token dat + thieu header -> 401; sai -> 401; dung -> 200 (DO: hien 200 khong can token); token rong -> 200 (dev).
- compose: `DB_PASSWORD= docker compose config` -> loi; co DB_PASSWORD -> ok va ports chua "127.0.0.1:" (script kiem tay).
- Backend gui header: test nam o WP-C (ExploreFeedTest). Hop dong chung: header `X-Internal-Token`, env `AI_SERVICE_TOKEN` hai phia.

## 4. Tuong thich
- API frontend giu nguyen: path, ten tham so (page/size/limit/q), default, shape ErrorResponse {timestamp,status,error,message,validationErrors}. Frontend dung size toi da 30 (DirectMessages getConversations(0,30)) < 50. Toggle follow giu `{isFollowing}`.
- Doi status code: like/comment post khong ton tai 500->404; xoa comment nguoi khac 500->403; sua/xoa post nguoi khac 409->403; post not found 400->404; user profile khong ton tai 400->404. Frontend chi doc `error.response.data.message` (CommentSection, PostModal) -> OK. Kiem lai trang Profile/PostDetail xu ly loi chung, khong so sanh 400.
- 401 khi token mat hieu luc -> frontend lib/axios.ts tu logout (dung hanh vi mong muon). Token cu (khong claim tv) van dung neu user tv=0 -> deploy khong logout hang loat.
- `/users/password` doi body String -> JSON: frontend khong goi -> an toan; ghi vao changelog.
- WS: client khong token se nhan STOMP ERROR thay vi ket noi an danh; frontend luon gui `Authorization` (useStompClient.ts:51) -> OK; sub `/user/topic/*` van duoc phep.
- Bat buoc truoc khi chay: v5 SQL (token_version) - neu quen, Hibernate loi cot -> moi request loi. Ghi ro trong README/PR.
- Env moi deu co default (AI_SERVICE_URL, AI_SERVICE_TOKEN rong, REDIS_PASSWORD rong). Rieng ai-service bat buoc AI_DATABASE_URL va compose bat buoc DB_PASSWORD (co chu dich - C1); .env hien co da co DB_PASSWORD; can them AI_DATABASE_URL vao .env.

## 5. Verify checklist
- [ ] Moi WP: commit test DO (ghi log ly do fail) truoc commit fix; test XANH sau fix.
- [ ] `cd backend-core && ./mvnw -o clean test` (offline) xanh, khong skip ngoai test gated; `./mvnw -o -DskipTests package` ok.
- [ ] IT: `IT_MYSQL=true ./mvnw test -Dtest=*IT` voi docker kilogram-mysql (race like/follow).
- [ ] `ai-service/.venv/Scripts/python -m pytest ai-service/tests -q` xanh; `docker compose config` ok khi co .env.
- [ ] Smoke tay (MySQL+Redis+AI+frontend): dang ky/dang nhap; sai mat khau 5 lan -> 429 + Retry-After, dung sau 15p ok; username khong ton tai cung message; deactivate -> tab khac goi API -> 401 + ve /login, WS bi ngat; login lai -> reactivate, profile hien lai; doi mat khau -> token cu 401, token moi ok; like double-click nhanh -> like_count +1, 1 thong bao; unlike 2 lan -> -1; follow/unfollow nhanh -> counter dung; xoa comment nguoi khac -> 403; like post id gia -> 404; sua post thay anh -> anh moi hien, anh cu bi xoa tren Cloudinary sau vai giay; tat AI service -> /explore tra fallback trong < 3s; dang bai voi nhieu follower -> thong bao den; `?size=100000` -> 400.
- [ ] Rui ro regression: (1) bo @Transactional + self-invocation -> LazyInitializationException khi map PostResponse (open-in-view=false) -> moi doc entity phai trong TransactionTemplate; (2) catch-all Exception nuot 404/405 cua Spring -> test o WP-0; (3) built-in method validation + @Validated o class -> validate 2 lan/ConstraintViolation 500 -> khong dung @Validated o class; (4) INSERT IGNORE nuot ca loi FK (post bi xoa giua chung) -> da check existsActiveById truoc, chap nhan; (5) AFTER_COMMIT event tu createComment/likePost: neu goi ngoai tx thi listener KHONG chay -> service phai @Transactional (giu); (6) merge UserServiceImpl/UserController nhieu WP -> merge theo thu tu, chay test sau moi merge; (7) LoginAttemptService in-memory mat khi restart / khong chia se giua instance -> chap nhan cho 1 instance, ghi TODO Redis.
- [ ] Ngoai pham vi (theo doi rieng): P1 keyset feed, P2-P10, endpoint follow PUT/DELETE idempotent, logout-all.

## 6. CAP NHAT TRANG THAI (2026-12-06)
### Da xong (C1-C4, H1-H5): 225 test backend xanh, 8 pytest xanh, chua commit.
### Khac plan ban dau (thuc te)
- Quy trinh: WP-A..F chay tren CAY CHUNG (khong worktree rieng), moi agent build trong ban sao rieng o scratchpad; khong co commit "test do" truoc commit fix -> bang chung red nam trong bao cao agent. WP-0/WP-E "red" chi la loi compile.
- Them ngoai plan: PostImageRepository (WP-E), getPostById 404 + reject createPost toan file rong (WP-C), existsActiveById cho unlike/likers (WP-D), chan SEND ngoai /app/** (WP-A), spring-boot-starter-data-jpa-test (WP-0).
- Merge order khong ap dung (cay chung).
### Rui ro/viec bo sot da them vao pham vi giai doan 2
- Race changePassword: tokenVersion+1 tinh trong bo nho -> doc lai tu DB sau incrementTokenVersion.
- IP lockout sau reverse proxy: getRemoteAddr = IP proxy -> ca he thong chung quota 20. Them `server.forward-headers-strategy: ${FORWARD_HEADERS_STRATEGY:none}`; deploy sau proxy tin cay thi dat `native`.
- Index thieu: posts(created_at), user_interactions(user_id,post_id,interaction_type) -> v5 SQL.
- P2 EntityGraph post.images voi Slice, P9 isFollowing dung existsBy, P10 show-sql/hikari/jdbc batch.
- ai-service P3 (NOT EXISTS, cache candidate pool, vectorize) va P4 (model swap nguyen tu, aggregate SQL, train nen).
- Kiem frontend co phu thuoc ma loi cu (400/409/500 -> 404/403/429).
### Giai doan 3 (verify runtime - can Docker): bat docker, ap v5 (+index) len kilogram_db, tao kilogram_test, chay IT_MYSQL race tests, boot app that, smoke curl (lockout, deactivate, doi mat khau, double like, size>50, explore fallback).
### Van ngoai pham vi: P1 keyset feed (doi contract), P5-P8 chat/search/cache, logout-all, PUT/DELETE follow idempotent, Redis cho LoginAttemptService khi chay nhieu instance.

## 7. RA SOAT LAI (2026-12-14)
Ket qua: backend 258 unit/context test xanh, race IT MySQL 7/7, ai-service 37 xanh. Chua commit.
Loi tim them va da va (test truoc):
- Chat: 2 tin nhan dong thoi cung hoi thoai -> deadlock (tai hien duoc tren MySQL) -> khoa hang conversation.
- Chat: con RuntimeException (500) -> 404/403; khong gui cho user deactivate; push WS sau commit.
- save() entity cu co the ghi de like_count/comment_count/num_of_followers/token_version -> updatable=false.
- Explore fallback rong khi 7 ngay khong co bai -> lay popular all-time. getUserPosts user khong ton tai -> 404.
Da thu va loai: comment dong thoi KHONG deadlock (Hibernate chay UPDATE truoc INSERT) -> khong them khoa, giu IT lam guard.
Con lai (chua lam, doi contract hoac loi ich nho): keyset feed (P1), Page -> Slice cho chat (P8), search LIKE '%kw%' (P7),
cache user theo request trong JWT filter (P6, anh huong thu hoi token), getNewsFeed/likedByMe cho explore.
