// Usage: npm i autocannon@8 && TOKEN=<jwt of a seed user> node load_test.js   (local instance only)
const autocannon = require('autocannon');
const token = process.env.TOKEN, base = 'http://127.0.0.1:8080/api';
const cases = [['Bảng tin', '/posts/feed?page=0&size=10'], ['Khám phá (gợi ý AI)', '/posts/explore?limit=20'],
  ['Hồ sơ người dùng', '/users/user2'], ['Tìm người dùng', '/users/search?q=user1'], ['Thông báo', '/notifications?page=0&size=20']];
(async () => {
  const out = [];
  for (const connections of [20, 100]) for (const [name, path] of cases) {
    const r = await autocannon({ url: base + path, connections, duration: 20, headers: { authorization: 'Bearer ' + token } });
    out.push({ name, path, connections, rps: Math.round(r.requests.average), p50: r.latency.p50, p97_5: r.latency.p97_5,
      p99: r.latency.p99, max: r.latency.max, total: r.requests.total, non2xx: r.non2xx, errors: r.errors, timeouts: r.timeouts });
    console.log(JSON.stringify(out[out.length - 1]));
  }
  require('fs').writeFileSync('load.json', JSON.stringify(out, null, 2));
})();
