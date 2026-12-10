# 上传到自己的 GitHub 私有仓库

上传目标是本地的 `repository` 文件夹。外层的发行文件、原电脑路径记录和排除清单不属于源码仓库。

上传前确认已包含根目录 [HANDOFF.md](../HANDOFF.md) 和它之后的本地提交。另一台电脑下载后，先按交接文档恢复环境，再继续开发；APK 签名和设备 API Key 不会自动随 Git 迁移。

## GitHub Desktop

1. 在 Desktop 中选择 **File → Add local repository**，选中本目录。
2. 确认当前分支为 `main`，检查文件和本地整理提交。
3. 选择 **Publish repository**，仓库名建议 `pizai`，保持 **Keep this code private** 勾选。
4. 发布后在 GitHub 页面确认可见性为 **Private**。

本地快照没有继承上游的 `origin`，不会把你的皮崽素材误推送到原 Jev 项目。

## 使用 Git 命令

先在 GitHub 创建一个空的 **Private** 仓库，不要再自动添加 README、License 或 `.gitignore`。然后在本仓库终端执行：

```powershell
git status
git remote -v
$repoUrl = Read-Host '粘贴新建私有仓库的 HTTPS 地址'
git remote add origin $repoUrl
git push -u origin main
```

上面的推送由你自行执行。本次整理没有创建远端仓库或推送任何文件。

## APK 和微信 ZIP

本地外层 `releases/` 保存当前 1.4 APK 和三套微信成品 ZIP，以及 SHA-256 校验值。需要共享时，在你新建的私有仓库创建 Release 并选择这些附件。设备备份、旧签名包和签名私钥不在交付文件中。

本仓库最大必需依赖约 47.8 MiB，浏览器单文件上传上限是 25 MiB，建议使用 Desktop 或 Git。APK 超过普通 Git 的 100 MiB 单文件限制，使用 Release 附件。依据：[GitHub 官方大文件说明](https://docs.github.com/en/repositories/working-with-files/managing-large-files/about-large-files-on-github)。
