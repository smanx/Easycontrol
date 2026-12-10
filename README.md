# 易控(Easycontrol)

## 简介

**原项目来源**：本项目基于开源项目 [Easycontrol](https://github.com/mingzhixian/Easycontrol) 二次开发。原项目基于 [Scrcpy](https://github.com/Genymobile/scrcpy) 深度定制，实现了安卓端控制安卓端，其最后一个版本为 V1.5.7；本项目从 v2.0.0 起在其基础上独立演进（当前仓库：[smanx/Easycontrol](https://github.com/smanx/Easycontrol)）。

**本项目特色**：
- 开源纯净：移除了原项目的激活与密钥管理模块，无任何授权限制，构建即可用
- 核心串流替换为官方 scrcpy-server v5.0.1，低延迟、启动快、支持音频传输
- 三种投屏方式：镜像 / 空扩展屏 / 单应用，同类别切换数据流不断
- APP 独立管理：收藏、最近运行、按设备隔离的独立配置
- 完善的状态保持：断线重连由配置决定、重连后自动恢复原视图状态
- 横竖屏全面适配：投屏选择页、设置页均针对横屏重新布局
- 可拖动的性能 HUD：横条/竖列、可选显示项、远端性能、标题开关、点击效果

**相比原项目（V1.x）新增的功能**：
- 核心串流替换为官方 scrcpy-server v5.0.1，音视频延迟优化（背压流控、控制通道分离、只渲染最新帧）
- 去除激活与密钥管理，彻底开源；新增可拖动性能 HUD（横条/竖列、可选显示项、远端性能、标题开关）
- 投屏方式选择界面（镜像 / 空扩展屏 / 单应用），APP 收藏、最近运行与独立配置（按设备隔离）
- 扩展屏内 APP 无缝切换（A→B→空→A 数据流不断），配置差异时三选一弹框提示
- 投屏中状态标识（设备列表流动绿框）、断连即时消失；断线重连由配置决定、重连后恢复原视图状态
- 镜像投屏连接前分辨率预检与降级询问；全屏/窗口化菜单交互（可拖动半透明悬浮按钮、位置记忆、空闲自动淡化）
- 投屏选择页与设置页 UI 重设计并适配横竖屏；中英文切换免重启
- 设备列表导入导出、拖动排序、导航条状态持久化、后台断连保活与自动重连

## 功能特色
- 使用简单
- 支持音频传输
- 多设备连接
- 支持有线连接
- 多设备剪切板同步
- 多设备共享主控端物理键盘(需配合微信输入法或QQ输入法等输入中文)
- 启动迅速
- 低延迟
- 支持分辨率自适应
- 良好的旋转支持
- 支持小窗显示与全屏显示
- 三种投屏方式（镜像 / 空扩展屏 / 单应用）与无缝切换应用
- APP 收藏、最近运行与独立配置
- 可拖动性能 HUD、中英文切换
- 横竖屏适配
- 功能齐全且精简小巧，安装包仅 1 MB 出头
- 最低支持安卓 5.0

## 软件下载
- [点击此处查看](https://github.com/smanx/Easycontrol/releases)

## 截图
<p align="center">
  <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/1.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/2.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/3.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/4.jpg" width="150"/>
</p>
<p align="center">
  <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/5.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/6.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/7.jpg" width="150"/> <img src="https://gitee.com/mingzhixianweb/easycontrol/raw/master/pic/screenshot/8.jpg" width="150"/>
</p>

## 构建
如果您想要自己构建，请注意以下几项
- 请遵循本项目的开源协议
- 本项目已移除激活与密钥管理模块，无需激活码或密钥即可构建使用

## 反馈
请在Github或Gitee提出Issue。

## 附加
- 基于 Easycontrol（原项目） [点击前往](https://github.com/mingzhixian/Easycontrol)
- ADB协议说明(官方的文档写的真烂，感谢cstyan大佬) [点击前往](https://github.com/cstyan/adbDocumentation)
- Scrcpy官方地址 [点击前往](https://github.com/Genymobile/scrcpy)
- 易控车机版(第三方用户专为车机进行了调整优化) [点击前往](https://github.com/eiyooooo/Easycontrol_For_Car)
