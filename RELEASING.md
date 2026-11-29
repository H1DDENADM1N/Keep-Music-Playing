# 发布与更新流程（交接文档）

本文档描述 Keep-Music-Playing 在 LSPosed 官方仓库发布新版本的完整流程，供接手维护者使用。

## 0. 关键地址

| 用途 | 地址 |
| --- | --- |
| 源码仓库 | https://github.com/H1DDENADM1N/Keep-Music-Playing |
| 模块仓库（只放文档和 Release） | https://github.com/Xposed-Modules-Repo/io.github.h1ddenadm1n.keepmusicplaying |
| LSPosed 模块页 / 全部版本 | https://modules.lsposed.org/module/io.github.h1ddenadm1n.keepmusicplaying/#releases |
| 提交 / 申诉入口 | https://github.com/Xposed-Modules-Repo/submission/issues |

## 1. 不可变项

以下内容一旦改变，会被当成另一个模块，老用户无法覆盖升级：

| 项目 | 当前值 | 说明 |
| --- | --- | --- |
| applicationId | `io.github.h1ddenadm1n.keepmusicplaying` | 模块仓库名必须与之一致 |
| 签名密钥 | `keystore.properties` 指向的 JKS | 不入库；丢失后只能换包名或让用户卸载重装 |
| Python/Java 包名 | `com.keepmusic.playing` | 与 `java_init.list` 中的入口类对应 |
| Xposed 元数据格式 | libxposed API 102 | `module.prop` 只保留 `minApiVersion`/`targetApiVersion`/`staticScope`，不要加 `id`/`version` 等旧字段 |
| 模块仓库 Description | `Keep-Music-Playing` | 为空不会被收录 |

签名密钥请离线备份（密码管理器或加密介质），并与源码仓库分开保管。

## 2. 版本号与 tag 规则

- `versionCode` 必须严格递增（整数）。
- `versionName` 用语义化版本，如 `1.0.2`。
- Release tag 必须是 **`versionCode-versionName`**，例如：

| versionCode | versionName | tag |
| --- | --- | --- |
| 2 | 1.0.1 | `2-1.0.1`（当前） |
| 3 | 1.0.2 | `3-1.0.2` |
| 4 | 1.1.0 | `4-1.1.0` |

标签中的空格会被官方机器人替换为下划线，但不要主动使用空格。tag 写错时机器人会自动校正，仍建议按规则手动填写。

## 3. 发版步骤

### 3.1 准备构建环境

本机默认 Java 是 10，Gradle 会失败；必须使用仓库内 JDK 17：

```bash
export JAVA_HOME="C:/Users/user0/Documents/Keep-Music-Playing/.tools/jdk-17.0.21.1+2"
```

macOS / Linux 换成已安装的 JDK 17 路径即可。

### 3.2 修改版本并构建

编辑 `app/build.gradle`：

```groovy
versionCode 3
versionName "1.0.2"
```

构建：

```bash
./gradlew :app:assembleRelease :app:lintRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`，签名读取未提交的 `keystore.properties`。

构建后必须自检包名、版本和 Xposed 元数据：

```bash
SDK=/c/Users/user0/AppData/Local/Android/Sdk
"$SDK/build-tools/36.0.0/aapt2.exe" dump badging app/build/outputs/apk/release/app-release.apk | head -2
unzip -l app/build/outputs/apk/release/app-release.apk | grep META-INF/xposed
"$SDK/build-tools/36.0.0/apksigner.bat" verify --print-certs app/build/outputs/apk/release/app-release.apk
```

预期：

- `package` 为 `io.github.h1ddenadm1n.keepmusicplaying`，`versionCode`/`versionName` 与新版本一致；
- 包含 `META-INF/xposed/module.prop`、`scope.list`、`java_init.list`；
- 签名证书与上一版本相同。

85 KB 左右的体积是正常的：libxposed API 是 `compileOnly`，不打进 APK。

### 3.3 真机验证（必做）

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
adb reboot
```

重启并重新连接 ADB 后验证：

1. LSPosed 中模块仍为启用状态，作用域包含「系统框架」和目标应用；
2. 打开模块 App，目标应用仍在上次配置中（同包名升级会保留配置）；
3. 按 README 第 10 节的验证矩阵测试焦点保护、降音量、极限模式；
4. 日志应出现新版本行为：

```bash
adb logcat -s KMP KMP-App KMP-System
```

未通过验证不要发布。

### 3.4 提交源码

只提交与本次发版相关的文件，不要引入 `keystore.properties`、JKS、构建产物：

```bash
git status
git add app/build.gradle README.md README_en.md   # 按实际改动调整
git commit -m "Release 1.0.2"
git push origin main
```

### 3.5 同步模块仓库文档（仅当 README / 许可文件有改动）

模块仓库不放源码，只放 `README.md`、`README_en.md`、`LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md`、`SUMMARY`。

该仓库的 `git push` 在本机经常出现 HTTP/2 中断，推荐用 GitHub Contents API 更新：

```bash
gh auth status   # 令牌失效时先执行 gh auth refresh -h github.com
for f in README.md README_en.md LICENSE NOTICE THIRD_PARTY_NOTICES.md; do
  name=$(basename "$f")
  node -e "const fs=require('fs');const c=fs.readFileSync(process.argv[1]).toString('base64');fs.writeFileSync('release/.body.json',JSON.stringify({message:'Update '+process.argv[2],content:c}))" "$f" "$name"
  gh api --method PUT "repos/Xposed-Modules-Repo/io.github.h1ddenadm1n.keepmusicplaying/contents/$name" --input release/.body.json --jq '.commit.sha'
done
rm -f release/.body.json
```

`SUMMARY` 很少变化，需要时用同样方法更新（内容为模块页列表的一句话摘要）。模块仓库 Description 只能在网页修改。

### 3.6 创建 Release

把 APK 重命名后再上传：

```bash
cp app/build/outputs/apk/release/app-release.apk release/Keep-Music-Playing-1.0.2.apk
```

准备更新日志文件（参考上一版的 `release/v1.0.1.md` 结构），然后发布：

```bash
gh release create 3-1.0.2 release/Keep-Music-Playing-1.0.2.apk \
  --repo Xposed-Modules-Repo/io.github.h1ddenadm1n.keepmusicplaying \
  --title "1.0.2" \
  --notes-file release/v1.0.2.md \
  --latest
```

也可以在网页手动创建：tag 填 `3-1.0.2`，标题填版本名，正文填更新日志，附加 APK。

规则：

- **每次更新都必须新建 Release 并附上新 APK**；
- 只替换已有 Release 的 asset 不会触发机器人重新索引，版本不会更新；
- `versionCode` 未递增的 APK 即使发出来，客户端也不会提示升级。

### 3.7 收录与验证

- 模块仓库更新后约 **3 个工作日**出现在 [modules.lsposed.org](https://modules.lsposed.org)。
- 验证 Release 内容：

```bash
gh api repos/Xposed-Modules-Repo/io.github.h1ddenadm1n.keepmusicplaying/releases \
  --jq '.[] | {tag_name,name,assets:[.assets[].name]}'
```

- 超过 3 个工作日未生效，到 submission 仓库开 issue 反馈，不要重复提交新模块。

## 4. 升级对用户的影响

| 场景 | 行为 |
| --- | --- |
| 同 applicationId + 同签名 | 可覆盖安装；LSPosed 启用状态、作用域、模块内配置保留 |
| APK 更新后 | 需要重启手机，system_server Hook 才会加载新代码 |
| 新增目标应用 | 重启手机或重启目标应用进程 |
| 更换签名或 applicationId | 视为新模块，用户必须卸载重装并重新授权，尽量永不发生 |

## 5. 常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| 安装后完全无效 | 检查 LSPosed 里启用的是不是当前包名；新包名不会继承旧包的启用状态和作用域；启用 + 作用域 + 重启 + 在模块内保存配置 |
| 新旧两个模块同时存在 | 旧包 `com.keepmusic.playing` 若仍启用会重复 Hook，停用或卸载 |
| 模块 App 保存后不生效 | LSPosed 服务未连接时保存只写本地，不会下发远程配置；确认模块已启用后重开 App 再保存 |
| APK 很小 | 正常，API 运行时由框架提供 |
| Release 发了但版本没变 | 未递增 `versionCode`，或只替换了旧 asset |
| 收录页 404 | 需要描述非空 + 含 APK 的 Release，且等待约 3 个工作日 |

## 6. 交接清单

- [ ] GitHub 账号能访问模块仓库（maintain 权限）；如需换人维护，先在仓库 Settings 添加协作者，权限不足时联系 Xposed-Modules-Repo 管理员
- [ ] 拿到发布签名密钥和 `keystore.properties` 密码，并确认可成功构建签名 Release
- [ ] 拿到 JDK 17、Android SDK 36 构建环境说明
- [ ] 确认模块仓库 Description 非空、README/SUMMARY 与源码一致
- [ ] 按第 3.2～3.3 节完整走一次构建 + 真机验证
- [ ] 按第 3.6 节发布一个测试版本（或用下一正式版本）确认 Release 流程可用

## 7. 每次发版检查清单

- [ ] `versionCode` 已递增，`versionName` 已更新
- [ ] `applicationId`、签名密钥、`META-INF/xposed/*` 未变
- [ ] `assembleRelease` + `lintRelease` 通过
- [ ] APK 自检：包名、版本、Xposed 元数据、签名证书
- [ ] 真机验证通过，日志正常
- [ ] 源码已提交并推送
- [ ] 模块仓库 README/SUMMARY 已同步（如有改动）
- [ ] Release 已创建：tag 为 `{versionCode}-{versionName}`，附带签名 APK
- [ ] 3 个工作日后确认模块页版本已更新
