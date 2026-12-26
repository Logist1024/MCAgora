# 网页控制台本地预览（开发用，不打包进 jar）

在没有 Minecraft 服务器的情况下，用真实前端三文件 + 假数据快速查看 UI。

```bash
node tools/web-preview/mock-server.mjs
# 打开 http://127.0.0.1:8791/
# 指定页面：?view=overview | guild | land | shop | daily | mail
```

- 直接读取 `src/main/resources/web/{index.html,app.css,app.js}`，所以改了前端刷新即可看到效果。
- `/api/*` 全部由 mock 返回；页面会自动以 `Steve` 登录（仅预览用）。
- 可用 `PORT=9000 node tools/web-preview/mock-server.mjs` 指定端口。
- 该目录不在 Maven `resources` 内，不会进入发布 jar。
