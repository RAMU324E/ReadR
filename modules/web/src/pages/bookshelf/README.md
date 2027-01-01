# ReadR Web 书架

Web 书架已内置于 ReadR。请将手机和电脑连接到同一局域网，然后在手机上开启 Web 服务。

项目地址 https://github.com/RAMU324E/ReadR

## 具体实现

使用 Vue3 开发

## 功能特性

- 本地存储阅读记录与设置
- 阅读主题切换
- 夜间模式
- 字号调节
- 字体调节
- 阅读宽度调节

## 使用方法

```shell
pnpm install
#安装项目
pnpm dev
#开发模式
pnpm build
#打包
pnpm lint:fix
#格式化代码
```

- 调试时，在 `.env.development` 中将 `VITE_API` 设为手机端 ReadR Web 服务的地址。
