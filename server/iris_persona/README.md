# Iris 人格服务

该服务把 `soul.md` 保留在服务端。Android 客户端只发送固定的场景代码和语言代码，不发送用户问题、模型回复、密钥、截图或精确位置。服务端返回一句短开场语，客户端再把完整的中性任务结果附在开场语之后。

## 服务端配置

私有人格文件和输出过滤词表放在仓库或部署目录之外，或者放在本仓库已忽略的 `secrets/iris-persona/`。不要提交这些文件、复制到 APK、写入日志或放入构建产物。`redactions.txt` 每行一个不得出现在输出中的服务端标识，空行和以 `#` 开头的行会忽略。

环境变量：

```text
IRIS_SOUL_PATH=/srv/iris/secrets/soul.md
IRIS_REDACTION_PATH=/srv/iris/secrets/redactions.txt
IRIS_UPSTREAM_URL=https://upstream.example/v1/chat/completions
IRIS_UPSTREAM_KEY=<operator-only-key>
IRIS_UPSTREAM_MODEL=<model-id>
IRIS_PERSONA_HOST=127.0.0.1
IRIS_PERSONA_PORT=8787
IRIS_UPSTREAM_TIMEOUT=8
IRIS_PERSONA_CACHE_SECONDS=900
```

启动：

```powershell
$env:IRIS_SOUL_PATH = 'D:\Unity\MobileObservatory\secrets\iris-persona\soul.md'
$env:IRIS_REDACTION_PATH = 'D:\Unity\MobileObservatory\secrets\iris-persona\redactions.txt'
$env:IRIS_UPSTREAM_URL = 'https://upstream.example/v1/chat/completions'
$env:IRIS_UPSTREAM_KEY = '<operator-only-key>'
$env:IRIS_UPSTREAM_MODEL = '<model-id>'
python .\server\iris_persona\app.py
```

测试：

```powershell
python -m unittest discover -s .\server\iris_persona -p 'test_*.py'
```

生产部署应由反向代理提供 HTTPS，并将上游密钥和 `soul.md` 放在服务器秘密管理系统中。`/v1/iris/decorate` 只接受：

```json
{"version":1,"scene":"general","locale":"zh-CN"}
```

允许的 `scene` 为 `greeting`、`identity`、`interests`、`feature`、`target`、`draft`、`state`、`general`。请求体超过 512 字节、包含额外字段或任意文本时返回 400。服务不会提供读取人格文件的接口。

## 安全边界

- 人格原稿只在服务端内存和上游模型请求中出现。
- 客户端源码和 APK 不包含人格正文，调试客户端也不能从本地取得正文。
- 模型输出限制为单行短句，并过滤人格原稿标识、URL、Markdown 和提示词泄露用语。
- 客户端只接受长度受限的一句话，失败时保留中性任务回复。
- 对强模型的提示词注入和复述风险不能完全消除。原稿仍应选择允许接收其内容的受控上游。
