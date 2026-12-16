# 发布到 Maven Central

> 维护者看的文档。使用者只需要知道坐标：`cn.pingyuanren:sdl3`。

- [0. 现状](#0-现状)
- [1. 一次性的准备](#1-一次性的准备)
- [2. 版本号](#2-版本号)
- [3. 发之前过一遍](#3-发之前过一遍)
- [4. 两条路](#4-两条路)
- [5. 快照（可选）](#5-快照可选)
- [6. 这套东西验过什么、没验过什么](#6-这套东西验过什么没验过什么)
- [7. 排错](#7-排错)
- [8. 相关文件](#8-相关文件)

---

## 0. 现状（2026-12-16）

| | |
|---|---|
| 发布配置、脚本、文档 | 就绪（`gradle/publish.gradle`、`deploy/publish-central.sh`），见第 6 节 |
| 真的发布 | **还没发过**。`cn.pingyuanren:sdl3` 在 Central 上还不存在 |
| namespace | `cn.pingyuanren` 已经验证过了（对应域名 `pingyuanren.cn` 的 DNS TXT 记录）；bs-ui 0.3.2 就是从它发的，不用再验 |
| 账号和签名钥匙 | 只在放了钥匙的那台机器上有（`GRADLE_USER_HOME/gradle.properties`）。没放的那台发不了（`pack` 也要签名钥匙），只能 `publishToMavenLocal` |

## 1. 一次性的准备

每个账号 / 每台发布机只做一回。

1. **Central Portal 账号**：<https://central.sonatype.com>。
2. **namespace**：已经有 `cn.pingyuanren` 了。
3. **GPG 钥匙**：公钥要发布到一个 keyserver（`keyserver.ubuntu.com`），Central 用它核对签名。已经有一把在用的就不用再建。
4. **用户令牌**：Portal 里 Account → *Generate User Token*，得到一对用户名 / 口令。
5. **写进 Gradle 的属性文件**：`${GRADLE_USER_HOME}/gradle.properties`（没设这个环境变量就是 `~/.gradle/gradle.properties`）。**这个文件不进仓库。**

```properties
centralUser=<令牌的用户名>
centralToken=<令牌的口令>
signingKey=<GPG 私钥，armor 导出，换行写成 \n>
signingPassword=<私钥的口令>
```

`signingKey` 那一行这么生成（`sed -z` 把换行换成 `\n` 两个字符）：

```bash
gpg --armor --export-secret-keys <钥匙号> | sed -z 's/\n/\\n/g'      # macOS 自带的 sed 没有 -z，换 gsed
```

> ⚠️ 只有写在 properties 文件里的时候 `\n` 才会被解成换行（是 `java.util.Properties` 干的）。用环境变量
> `ORG_GRADLE_PROJECT_signingKey` 或者 `-PsigningKey=` 传的话，要给带真换行的原文；给一行 `\n` 的话 Gradle 报
> `Could not read PGP secret key … secret key ring doesn't start with secret key tag: tag 0xffffffff`。

配没配好，不用联网就能验：

```bash
./gradlew centralBundle -PcentralRelease=true               # 能签名、能打出 build/central-bundle/ 下的 zip 就对了
```

## 2. 版本号

- 版本号在 `gradle.properties` 的 `projectVersion`。
- **不能带 `-SNAPSHOT`**：bundle 那条路直接不收；staging 那条路快照会去 snapshot 仓库（见第 5 节）。
- **一个版本号在 Central 上只能用一次**：发出去就改不了、删不掉。发错了只能换一个号重发。
- 首发就是 `0.2.13`（仓库里现在是 `0.2.13-SNAPSHOT`）。0.2.12 的代码之后动过——开源准备加了许可头、发布配置——按"代码有动就升级"
  （2026-12-16 定的）升一号。发完打标签（`git tag v0.2.13`），再把 `projectVersion` 升到下一个 `-SNAPSHOT`。
- 不想改文件、只想临时换个号：`VERSION=0.2.13 deploy/publish-central.sh bundle`（脚本会把它当 `-PprojectVersion` 传给 Gradle）。

## 3. 发之前过一遍

- [ ] `projectVersion` 是正式版本号（不带 `-SNAPSHOT`）
- [ ] `README.md` / `README.en.md` / 上手文档里写的版本号对得上
- [ ] 根目录有 `LICENSE`（MPL 2.0 全文）和 `NOTICE`
- [ ] 新加的、自己写的源文件都带 MPL 头；从 libGDX 拷来的文件保持 Apache 头和 `[COPIED VERBATIM]` / `[SDL3 CHANGE]` 标注
- [ ] `./gradlew build` 过；`./gradlew :sdl3:noDesktopCheck` 过（发布任务会自动带上它）
- [ ] `deploy/publish-central.sh pack` 打出来的包里的文件对（见 4.1）

## 4. 两条路

Central 没有官方的 Gradle 插件（见 [官方的 Gradle 页](https://central.sonatype.org/publish/publish-portal-gradle/)）。这里的配置用 Gradle 自带的
`maven-publish` + `signing`，两条路都支持，账号和签名是同一套：

| | ① bundle（推荐） | ② staging |
|---|---|---|
| 走的接口 | Portal Publisher API（Portal 自己的接口） | OSSRH Staging API（给"只会 PUT"的工具留的兼容层） |
| 怎么传 | 签名后发到本地目录，打成一个 zip，上传这一个文件 | Gradle 一个文件一个文件地 PUT 上去 |
| 传完以后 | Portal 里直接有一个部署 | 还得再调一次 `manual/upload` 才在 Portal 里出现（脚本接着做） |
| 官方的态度 | 推荐这条 | 迁移用的，希望以后大家都走 Portal API |
| bs-ui 发 0.3.2 用的 | — | 就是这条 |

两条路**缺省都停在"通过校验、等人发布"**：包传上去了，外面还下载不到。到 <https://central.sonatype.com/publishing> 里点 Publish，
或者跑 `deploy/publish-central.sh release <部署号>`，才真发出去。**发布以后收不回。**

### 4.1 ① bundle

```bash
deploy/publish-central.sh bundle          # 打包 + 上传，停在"通过校验"
deploy/publish-central.sh release <部署号>   # 看一眼没问题，再发布
```

`bundle` 分开就是两步，中间可以检查、可以换机器：

```bash
deploy/publish-central.sh pack            # 只打包，不联网：build/central-bundle/gdx-backend-<版本>.zip
deploy/publish-central.sh upload build/central-bundle/gdx-backend-0.2.13.zip
```

zip 里的结构（中央仓库要求的 Maven 目录布局，以 `cn/pingyuanren:sdl3:0.2.13` 为例）：

```
cn/pingyuanren/sdl3/0.2.13/
    sdl3-0.2.13.jar             sdl3-0.2.13.jar.asc             .md5 .sha1 .sha256 .sha512
    sdl3-0.2.13-sources.jar     （同上）
    sdl3-0.2.13-javadoc.jar     （同上）
    sdl3-0.2.13.pom             （同上）
    sdl3-0.2.13.module          （同上；Gradle 的模块元数据）
```

不想要了：`deploy/publish-central.sh drop <部署号>`。

`build/central-bundle/gdx-backend-<版本>.zip` 也可以不上传脚本，直接到 Portal 页面里点 *Publish Component* 手工选这个文件——效果一样。

### 4.2 ② staging

```bash
deploy/publish-central.sh staging         # PUT + 转到 Portal，停在"通过校验"
deploy/publish-central.sh release <部署号>
```

PUT 完 Portal 里却看不到的时候（脚本没拿到部署号），看还停在兼容层里的仓库：

```bash
deploy/publish-central.sh repos           # 列出 key 和状态
```

### 4.3 不用脚本的时候：手工的几条 curl

令牌的用法是 `Authorization: Bearer <base64(用户名:口令)>`：

```bash
TOKEN=$(printf '%s:%s' "$CENTRAL_USER" "$CENTRAL_TOKEN" | base64 | tr -d '\n')

# 上传 bundle
curl -X POST -H "Authorization: Bearer $TOKEN" \
     --form bundle=@build/central-bundle/gdx-backend-0.2.13.zip \
     "https://central.sonatype.com/api/v1/publisher/upload?name=gdx-backend-0.2.13&publishingType=USER_MANAGED"
# 回话就是一个部署号

# 查状态
curl -X POST -H "Authorization: Bearer $TOKEN" \
     "https://central.sonatype.com/api/v1/publisher/status?id=<部署号>"

# 发布 / 丢弃
curl -X POST   -H "Authorization: Bearer $TOKEN" "https://central.sonatype.com/api/v1/publisher/deployment/<部署号>"
curl -X DELETE -H "Authorization: Bearer $TOKEN" "https://central.sonatype.com/api/v1/publisher/deployment/<部署号>"
```

Gradle 往 Staging API 的 PUT 走的是 HTTP Basic（同一对用户名 / 口令），和 bs-ui 的 `gradle/publish.gradle` 一样。

## 5. 快照（可选）

快照不走 bundle，也没有校验那一套，直接 PUT 到 Central 的 snapshot 仓库：

- **先在 Portal 里给这个 namespace 开快照**：Namespaces 页 → `cn.pingyuanren` 那一行的下拉菜单 → *Enable SNAPSHOTs*（一次性）。
- 快照不校验、会被覆盖，而且大约 90 天以后会被清掉——它是给测试的人试用的，不是正式版本。

```properties
projectVersion=0.2.14-SNAPSHOT
```

```bash
deploy/publish-central.sh staging
# -> https://central.sonatype.com/repository/maven-snapshots/cn/pingyuanren/sdl3/0.2.14-SNAPSHOT/
```

使用方要加这个仓库：

```groovy
repositories { maven { url 'https://central.sonatype.com/repository/maven-snapshots/' } }
```

平时开发用 mavenLocal 就够了（`./gradlew :sdl3:publishToMavenLocal`），不一定需要往 Central 发快照。
想在正式发布以前让别人试一个"过了校验"的版本，用 bundle 那条路传上去、停在 `VALIDATED` 不发布，Portal 支持把这种部署当仓库引用
（见官方 Publisher API 页的 *Manually Testing a Deployment Bundle*）。

## 6. 这套东西验过什么、没验过什么

**2026-12-16 在本机验过的**（没碰真的 Central——这台机器上没有账号和钥匙，而且发布要等人发话）：

- `publishToMavenLocal`：主 jar、sources jar、javadoc jar、POM（含名字、描述、地址、许可证、开发者、SCM）都对。
- `centralBundle`：用一把临时生成的、带口令的 GPG 钥匙按 `0.2.13` 走了一遍——签名、`.asc`、四种校验和都在，
  三个 jar 的签名拿临时公钥验过是好的，zip 完好、路径全是正斜杠、没有 `maven-metadata.xml`。
- 脚本对着本机的假服务器（imitation Portal Publisher API 和 OSSRH Staging API 的几个端点，会核对令牌）跑了 16 项，全过：
  - `bundle`：打包 → 上传 → 轮询到 `VALIDATED` → 停下并提示怎么发布
  - `status` / `release`（到 `PUBLISHED`，给出 repo1 的地址）/ `drop`
  - `staging`：Gradle 用 Basic 认证 PUT 了 35 个文件 → 转到 Portal → `VALIDATED`
  - 该拦的：快照版本打包、没账号、令牌不对（HTTP 401）——都是退出码 1 加一句说明

**没验过的**（第一次真发的时候留意）：

- 真 Central 的行为：校验规则怎么判、`manual/upload` 的回话里有没有 `deploymentId`（没有的话脚本会提示到 Portal 页面里看）、发布以后多久能在
  `repo1.maven.org` 上下载到。
- 快照那条路一次没跑过。

## 7. 排错

| 现象 | 多半是 |
|------|--------|
| `Could not read PGP secret key` | `signingKey` 的格式不对，见第 1 节的提醒；或者口令不对 |
| 没有中央仓库的账号……（脚本退出来） | `gradle.properties` 里没有 `centralUser` / `centralToken`，或者环境变量没设 |
| HTTP 401 | 令牌不对，或者用的是 OSSRH 时代的旧令牌（要 Portal 里生成的） |
| HTTP 403 | namespace 不是你的：`cn.pingyuanren` 已经验证过，别改 group |
| 部署的状态是 `FAILED` | `status <部署号>` 看 `errors`：少签名、少 sources / javadoc、POM 缺必填项、版本号已经发过，都是常见的 |
| staging 传完了，Portal 里什么都没有 | 没调 `manual/upload`。`deploy/publish-central.sh repos` 列出仓库，再按提示转过去 |
| staging 里有一个坏掉的仓库，后面的发布都进不去 | 上一次传到一半失败了。`repos` 找到它的 key，`curl -X DELETE …/manual/drop/repository/<key>` 丢掉 |
| `Could not PUT …` 连不上 | 网络 / 代理。端点能用 `-PcentralStagingUrl=` 换（脚本认环境变量 `CENTRAL_STAGING_URL`） |
| 上传被拒，说太大 | bundle 上限 1 GB。这个包不到 5 MB |
| 发完了想改 | 改不了。Central 上的东西不可变，换一个版本号重发 |

Central 按月限制发布的文件数、发布次数和总大小（见 [Maven Central Publishing Limits](https://central.sonatype.org/publish/maven-central-publishing-limits/)），平时发版本碰不到。

## 8. 相关文件

| 文件 | 干什么 |
|------|--------|
| `gradle/publish.gradle` | 发布配置：sources / javadoc jar、POM 元数据、签名、两个仓库（`centralPortal` / `centralBundle`）、根工程上的 `centralBundle` 任务（几个模块打进一个 zip） |
| `sdl3/build.gradle` | `ext.publishArtifactId` / `publishDescription` / `publishToCentral`（往 bundle 里算）+ `apply from: gradle/publish.gradle`；发布任务依赖 `noDesktopCheck` |
| `deploy/publish-central.sh` | 一键脚本：`staging` / `pack` / `upload` / `bundle` / `status` / `release` / `drop` / `repos`。Windows 上在 Git Bash 里跑 |
| `gradle.properties` | `projectVersion` |

官方文档：[要求](https://central.sonatype.org/publish/requirements/) · [上传 bundle](https://central.sonatype.org/publish/publish-portal-upload/) ·
[Publisher API](https://central.sonatype.org/publish/publish-portal-api/) · [OSSRH Staging API](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/) ·
[快照](https://central.sonatype.org/publish/publish-portal-snapshots/)（端点和规则以官方为准；这份文档是 2026-12-16 照着官方文档写的）。
