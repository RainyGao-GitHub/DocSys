# CURRENT_STATE_ActiveX控件pptx显示空（缺陷卡）

> 状态：**根因定案 + 三处修复完成 + 命令行全链验证通过，待 Eclipse touch/重启/用户浏览器实测/提交**（2026-12-21 分析 session）
> 归属：**双层根因**：①显示空白=前端 sdkjs 7.0.1 不解析 bin 的 controls 记录（产品代际错配，非移植错）②bin→pptx 控件截断=两处 Java 移植缺陷
> 严重程度：**中**（文件可打开，控件区域显示空白）
> 首个分析对象：`activex_checkbox.pptx`（12 样例全套已批量验证）

## 一句话

12 个 ActiveX 控件 pptx 控件区域显示空白。Java pptx→bin 链其实**完整保留了控件**（WMF→SVG 转换也有效、SVG 内嵌 PNG 有真实控件外观），
但**前端 sdkjs 7.0.1 根本不解析 bin 里的 controls 记录**（apply_changes 实证：0 控件 0 pic 存活）→ 浏览器空白；
C++ x2t 7.0.1 同代际（产物 media 空、控件全丢，同样空白）。修复 = pptx→bin 时把控件 Fallback 预览图注入 spTree（Java 增强先例），
另修 bin→pptx 链两处缺陷（ActiveX_xml.m_oId 裸 null NPE + Media_write 条件反转）。

## 根因链（实证完备）

1. **pptx→bin（Java）无缺陷**：源 slide1.xml 是 `p:cSld > p:controls > mc:AlternateContent ×3`（Choice=VML 版 control /
   Fallback=control+p:pic+WMF 预览）。Controls.fromXML 正确选 Fallback；3 控件+3 图全部入 bin；media/ 里 wmf 原样 + **svg 伴随文件**
   （display1imageN.svg = WMF 渲染的内嵌 PNG 包装，分析确认含 checkbox+文字真实外观）。
2. **前端 sdkjs 7.0.1 是空白的直接根因**：slide/sdk-all.js 无 p:control/imgW/spid 处理；apply_changes（GraalJS+同款 sdkjs 打开 bin
   回写 pptx）实证 p:control=0、p:pic=0、blip=0——controls 记录被整跳过。浏览器同链路 → 空白。
3. **C++ x2t 7.0.1 完全丢控件**（bin 无 CheckBox1、media 空、rId2/4/6/8 只是超链接表）——即官方同版行为也是空白；
   Java 移植源是**更新的 C++ core**（有 Controls.h/ActiveX 序列化），与部署 sdkjs 代际错配。
4. **bin→pptx（CPPTXFile 直转，不经 sdkjs）只恢复 1/3 控件**：debug 抓到两层连环 NPE（详见下）。

## 修复内容（office 仓库 3 文件，已编译到 WebRoot/WEB-INF/classes）

| 文件 | 缺陷 | 修复 |
|---|---|---|
| `OOXML/OOX/ActiveX_xml.java` | `ActiveX_xml_init()` 漏构造 `m_oId`（裸字段 null）→ fromPPTY:442 `m_oId.m_pPointer=` NPE → Controls 读取中断只剩 1 个（slide 级 catch 吞掉，坑 27 家族；2026-12-20 tdf111980 只在 ReadAttributes 两处加了惰性构造，fromPPTY 路径漏网） | init 补 `this.m_oId = new nullable<CRelationshipId>();`（1 行） |
| `OOXML/OOX/Media.java` | `Media_write` 条件反转：C++ `false == m_Data.empty()`（数据在→内存写）被移植成 `false == m_Data.IsInit()`（数据**不在**→内存写）→ activeX .bin 媒体（m_Data 在）走错分支 `IsFileExist(null)` NPE；else 分支 m_filename null 无守卫 | 改 `if (m_Data.IsInit() && m_Data.m_pPointer.length > 0)` + `else if (m_filename != null && ...)`（C++ 空串语义，坑 16/31 家族） |
| `OOXML/PPTX/Logic/CSld.java` | （增强非缺陷）sdkjs 7.0.1 渲染不了 controls 记录 | fromXML 读入 controls 后把每个控件 Fallback 的 p:pic 包成 SpTreeElem **注入 spTree 末尾**（共享引用不拷贝；父指针链经 Control→CSld→Slide 仍可达）；controls 记录照常写出保真 |

CRLF 文件（CSld/Media）均用 python 字节级替换，git diff 验证无行尾污染（18+4 行纯新增/替换）。

## 验证结果（2026-12-21，全部命令行）

- pptx→bin（checkbox）：ret=0，bin 59885→60656B，CheckBox1/2/3 与 display1image1/2/3 引用各 ×3（spTree+controls+media 表），media 3 svg+3 wmf
- **直转 bin→pptx**：ret=0，slide1 = spTree 3 pic + p:controls 3 control（r:id→activeX xml），`ppt/activeX/activeX{1,2,3}.xml+.bin+rels` 全恢复，media 3 wmf，**0 异常**
- **apply_changes（GraalJS sdkjs，浏览器同款打开链）**：ret=0，sdkjs 模型 **3 pic 存活**、blip 3、media 3（注意：apply_changes 需 bin 旁带 media/ 目录，sdkjs 只写 bin）
- 12 样例批量 pptx→bin：**12/12 ret=0**，注入模式一致（svg_refs=3×图数；picture 17 图、fontproperties 8、textbox 4、listbox 2/3 图共享）
- sdkjs 存活抽验：picture 17/17、fontproperties 8/8、textbox 4/4、listbox 3 pic/2 media（两控件共用一图）
- 回归：verify_doc_pipeline -Fast **全 PASS**（123.doc 604707B 基准不变）；普通 pptx（商业计划书 output）修复前后 bin 逐一字节对比
  仅差运行可变字节（同码两次运行同样差 4 字节，media mtime 区）——**无控件 slide 零结构性影响**

## 已知边界 / 观察项

- **direct bin→pptx 路径双写**：同一 pic 在 spTree 和 controls Fallback 各一份（cNvPr id 重复 5,7,8）。PowerPoint 视觉重叠无差（同 xfrm 同图），
  严格校验可能嫌 id 重复。edit-save 主路径无此问题（sdkjs 丢 controls 记录只剩 spTree 份）。未修，待用户裁定是否需要。
- **编辑语义**：注入后控件预览可被当普通图片选中/移动/删除；控件功能性（ActiveX 数据）在 sdkjs 7.0.1 世代保存时仍丢（上游限制，无可修）。
- **bin→PDF（8195→513）该文件失败**（`TypeError: Cannot read property "Hva" from undefined`）——**既有问题**（修复前旧 bin 同错，
  与本次改动无关；x2t 双参模式不支持该方向未对照）。打印/预览该批文件是否受影响待用户确认，如需修另立卡。
- svg 内嵌 PNG 的 WMF 渲染文字略有重影（LibreOffice WMF 字形渲染质量），显示可辨但不完美——上游 WMF 渲染器质量，未动。

## 分析纪律（照旧）

- 方法论：`DevAgentControl/OFFICE文件排查方法与经验总结.md` §二 标准流程
- scratch：`office/test/tmp/activexpptx/`（java_out2=新 bin、roundtrip4=直转 pptx、ac_out2=sdkjs 链、batch*=12 样例）
- DiagTiming 用法注意：withchanges 需要 ①formatTo=129（8195→8195 会 TCD_PPTT_BIN2 失败）②bin 旁 changes/changes0.json（`[]` 即可）③**bin 旁 media/ 目录**（sdkjs 只写 bin，媒体留在磁盘）

## 部署状态（2026-12-21 12:01，按 devDocs/本地开发Tomcat部署与启动指南.md）

- 3 文件已 javac `-g` 编到工作区 classes → `PublishDev.bat` 增量发布 → webapps 副本 class 时间戳确认新版（11:03/11:05）
- dev Tomcat 已重启并就绪：`Server startup in 29554 ms`，8100 = dev Tomcat（启动前核实非 Eclipse），login/projects 200、.do 302
- **无需 Eclipse touch**（本次全程走指南 §5.2 命令行编译+发布路径）

## 部署时发现的环境问题（与本卡修复无关，报用户裁定）

1. `docsys_console.log` 已涨到 **1.49GB**（无轮转；12-16 前的隐藏启动都在追加）——已按指南"排查完可直接删"删除重建。建议后续加大小轮转。
2. `docsys_restart.bat` 默认隐藏模式（`Start-Process -FilePath 'xxx.bat' -WindowStyle Hidden`）在本环境（ZCode Git Bash 发起）**静默失败**——不拉起进程、不写日志、无报错（干净日志下复现）。可用的替代形式：`Start-Process cmd.exe -ArgumentList '/c','"bat路径"' -WindowStyle Hidden`。脚本源头在 `WebRoot/web/sales/docsysStartScripts/Windows/`，是否改由用户裁定。

## 下一步（用户侧）

1. 浏览器实测：打开 `activex_checkbox.pptx` 等，确认控件区域显示预览图（非空白）；顺带抽查 picture（17 图）
2. 实测通过后提交（office 仓库 3 文件）

---

> **归档（2026-12-21，主 session 代执行）**：用户阶段性验收"activeX 控件的支持先做成这样可以了"，12 个测试样例已移入 `Slide文件可以打开但内容显示不正确/已修复/` 子目录。后续要做深 ActiveX 支持时从本卡续做。
