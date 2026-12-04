# 上游来源

本目录是 [`lemonteaau/smartisan-ui-skill`](https://github.com/lemonteaau/smartisan-ui-skill) 的离线副本。

| 项 | 值 |
| --- | --- |
| 上游仓库 | <https://github.com/lemonteaau/smartisan-ui-skill> |
| 同步提交 | `3472aac44a30f150b078a3d007f1d09d7865ba87`（2026-10-17） |
| 同步日期 | 2026-12-04 |
| 上游许可 | 代码与文档 MIT；设计素材 CC BY 4.0（见 [ATTRIBUTION.md](ATTRIBUTION.md)） |
| 设计来源 | [Smartisan OS UI Kit (Unofficial)](https://www.figma.com/community/file/1419385240874679870)，Paix Chan，CC BY 4.0 |

## 收录了什么

| 本目录 | 上游路径 | 说明 |
| --- | --- | --- |
| `references/*.md` | `references/*.md` | 原样复制，未改动 |
| `references/screenshots/` | `references/screenshots/` | 17 页参考图，原样复制 |
| `assets/tokens.json` | `assets/tokens.json` | W3C DTCG token，原样复制 |
| `assets/icons/`、`assets/icons-sprite.svg` | 同路径 | 原样复制 |
| `assets/smartisan.css`、`smartisan.js`、`demo.html` | 同路径 | 网页参考实现，原样复制 |
| `assets/flutter/*.dart` | `assets/flutter/` | 只取主题与动效常量四个文件（见下） |
| `LICENSE` | `LICENSE` | 上游 MIT 全文 |
| `README.md`、`ATTRIBUTION.md`、`UPSTREAM.md`、`android-compose.md` | — | 本项目自己写的，重新同步时不要被覆盖 |

`assets/flutter/` 只保留了 `smartisan_theme.dart`、`smartisan_palette.dart`、`smartisan_accent.dart`、`smartisan_motion.dart` 四个文件，用作原生移植时的数值参考；整套 Flutter 组件（约 1 MB）与图标字体没有收录，因为本项目不使用 Flutter。

## 没有收录什么

| 上游路径 | 原因 |
| --- | --- |
| `assets/flutter/smartisan_widgets.dart`、`smartisan_interaction.dart` 等组件实现 | 本项目不使用 Flutter |
| `assets/flutter/glyphs/`（图标字体） | 同上，Android 端用 `assets/icons/*.svg` 转 VectorDrawable |
| `assets/brand/` | 上游标注为商标展示用途，不得用于产品 |
| `assets/kit-renders/` | 像素核对用的原始渲染，本项目的参照物是截图 |
| `docs/`（效果展示图） | 体积占 1.3 MB，对实现没有帮助 |
| `tools/`、`.github/` | 上游自己的构建与校验脚本 |

## 重新同步

```sh
git clone --depth 1 https://github.com/lemonteaau/smartisan-ui-skill /tmp/smartisan-ui-skill
rsync -a --delete /tmp/smartisan-ui-skill/references/ design/smartisan/references/
cp /tmp/smartisan-ui-skill/assets/{tokens.json,smartisan.css,smartisan.js,demo.html,icons-sprite.svg} design/smartisan/assets/
rsync -a --delete /tmp/smartisan-ui-skill/assets/icons/ design/smartisan/assets/icons/
cp /tmp/smartisan-ui-skill/assets/flutter/{smartisan_theme,smartisan_palette,smartisan_accent,smartisan_motion}.dart design/smartisan/assets/flutter/
```

同步后更新本文件的「同步提交」与「同步日期」，并确认 [ATTRIBUTION.md](ATTRIBUTION.md) 的署名与上游一致。