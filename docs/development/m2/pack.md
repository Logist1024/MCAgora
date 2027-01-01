# M2 复验｜资源包 HTTPS 传输 · 2027-01-01（香港）

**隔离传输与交付文件检查通过，不是公网或 Minecraft 图形客户端验收。** [本轮结果](pack.json) · [资源工具与授权边界](../../../assets/m2/README.md) · [独立下载器](../../../tools/m2-check/pack/check.py) · [本机临时服务](../../../tools/m2-check/pack/pack_https.py)

仓库根目录，用 Python 3.11+ 和 OpenSSL 3 执行，无须启动游戏、安装证书或修改主机配置。两条命令均应退出 0；第二条只有所有断言通过且服务已关闭后才会输出结果。

```sh
python3 -B assets/m2/build.py --check
python3 -B tools/m2-check/pack/check.py
```

1. 本机随机端口只绑定 `127.0.0.1`。单次生成临时 CA 和仅对 `pack.mcagora.test` 有效的证书，下载器在本次连接上把该主机名映射到回环地址；TLS 校验证书链、主机名，HTTP 保留域名与端口。未更改系统信任、DNS 或 hosts，未启动公开服务。不要把这个域名或临时证书交给服主作为正式下载地址。
2. 实际 TLS 1.3 下载返回 HTTP 200、`application/zip`、25,048 字节，与本地 [ZIP](../../../assets/m2/mcagora-26.1.2.zip) 逐字节一致，SHA-1 为 `b74503457c2b4a04bbb502ec458b98233173dbc7`。下载器从响应字节流验证 75 个 ZIP 条目及 CRC、84.0 元数据和许可，沿物品定义、模型、纹理核对 24 条引用。解码封面及全部 24 张纹理的 PNG 数据并查 CRC，每张 48×48 纹理与相应 24×24 原图的 2 倍最近邻结果逐像素一致。24 处回退材质名与 [Java 菜单](../../../src/main/java/dev/mcagora/preview/Showcase.java) 一致，仅核映射，非画面确认。
3. 缺失路径返回 404 且无包内容，错误哈希在解析前被拒，证书主机名不符在 TLS 握手即被拒。退出后确认临时证书移除、回环端口不再监听。测试未上传任何 ZIP；玩家真实网络可达性、游戏内成功加载、回退造型仍需另核。
