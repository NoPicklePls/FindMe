# FindMe

FindMe 是一个 Windows 本地文档助手。JavaFX 桌面窗口和命令行共用文件名检索、属性筛选和离线正文检索代码。

**当前做到 4.7.2　已追加统一设置、任务检索、工作区概览与批量添加。** 可在[查找结果中整理文件](#查重和相似版本)，将分散在不同目录的资料[加入工作区](#虚拟工作区)，按分类和标签查看并[导出副本](#整理与导出)，[核对原件变化](#导出复核)。[云端搜索](#自然语言搜索)按需开启，普通查找可离线使用。默认只索引文件信息，正文检索和内容比较需要正文授权。可先用[样例演示](#用样例体验整理)试用。

从 GitHub 下载源码后，可按[运行桌面窗口](#运行桌面窗口)中的步骤启动。仓库不含安装包，如需生成 Windows 安装程序，请参照下方的重新打包说明。

## Windows 安装版

双击 `deliverables\FindMe-0.1.1.exe` 安装到当前用户的 `%LOCALAPPDATA%\FindMe`。桌面和开始菜单会添加 FindMe 快捷方式。自带 Windows x64 Java 运行环境，无需另装 JDK。当前安装包未签名。升级或通过 Windows“已安装的应用”卸载前请先从托盘完全退出。

个人库和设置保存在 `%LOCALAPPDATA%\FindMeData\data\library`，日志在 `%LOCALAPPDATA%\FindMeData\logs\findme.log`，均在安装目录之外。卸载保留这些文件。要清除已记住的密钥，请在卸载前打开“设置 → AI 助手 → 数据与隐私”删除密钥。

**从项目版迁移**　安装版首次使用空库，不会自动读取项目目录。若要沿用原库，在第一次启动安装版前完全退出项目版，备份并复制项目的整个 `data\library` 到 `%LOCALAPPDATA%\FindMeData\data\library`。确保目标目录尚不存在，勿合并或覆盖两个库。原文件路径应保持不变。两份库之后独立更新。Windows 凭据与库路径绑定，安装版需重新保存密钥。

**重新打包**　在 Windows x64、JDK 25 环境用 PowerShell 执行 `.\scripts\package-windows.ps1 -Version 0.1.1`。脚本执行 Maven 验证，从 NuGet 获取 WiX 3.14.1 并核对 SHA-256，再用 jpackage 打包。已生成最新 JAR 时可加 `-SkipBuild`。升级请提高版本号并沿用脚本中的升级标识。安装包位于 deliverables，构建临时目录可通过 Maven clean 清理。

## 本地 JSON 命令行

先在桌面端授权文件夹并等待索引完成。安装后在 PowerShell 运行以下命令。示例路径和工作区编号请换成查询返回的值。项目版可在项目根目录用 `java -jar .\target\findme.jar` 替代 `& $cli`，使用项目自己的文件库。

```powershell
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$cli = "$env:LOCALAPPDATA\FindMe\FindMe-CLI.exe"
& $cli search "线程池"
& $cli detail "D:\课程资料\实验 报告.txt"
& $cli workspaces
& $cli workspace 1
```

- `search` 查询在线且未暂停的来源，按文件名和获授权正文匹配，最多 256 个字符。每项包含文件信息 file、命中依据 match（name 或 content）和命中段落数 paragraphs。两者均命中时标记 content。
- `detail` 使用已索引的绝对路径，返回名称、路径、扩展名、字节数和创建、修改时间。不会直接打开指定文件。
- `workspaces` 返回工作区列表，例如 `{"status":"ok","data":[{"id":1,"name":"期末"}]}`。`workspace 1` 列出当前仍可访问的工作区文件。
- 每次输出一行 UTF-8 JSON，不向云端发送请求。成功退出码为 0，无匹配返回空数组。库未初始化、文件或工作区不存在、查询失败返回 1，参数错误返回 2。示例错误为 `{"error":"library_unavailable"}`。

## 运行桌面窗口

在项目根目录的 PowerShell 中运行以下命令。本机用 Windows 11、JDK 25 编译为 Java 21，Maven 会自动获取 JavaFX 21.0.13 的 Windows 运行库。已有本轮 JAR 时直接执行第二行。

```powershell
.\mvnw.cmd clean verify
java -jar .\target\findme.jar
```

也可以执行 `java -jar .\target\findme.jar desktop`。第一次构建需要联网，依赖齐全后可以用 `.\mvnw.cmd -o clean verify`。在 Windows 上重新构建前请先关闭正在使用这个 JAR 的窗口。单 JAR 从类路径加载 JavaFX，本机控制台会提示 `unnamed module`，JDK 25 还可能提示图形库使用 `sun.misc.Unsafe`。本轮已验证这两条提示不影响窗口运行。

1. 在[首页](docs/screenshots/settings-home.png)把鼠标移到气泡上，或按 Tab 让气泡放大并显示名称，相邻入口会向两侧让开。点击第 3 个气泡展开文件查找页。点击右下角齿轮进入[设置 → 外观](docs/screenshots/settings-appearance.png)，选择预设或本地 JPG、PNG。设置立即保存。个人库中的 settings.properties 记录选择，本地图片另存为适配屏幕的 wallpaper.png，不记录原图路径。移动原图不影响下次启动，改用预设或恢复默认会清理缓存。
2. 文件查找默认进入“我的文件库”。首次使用时点“添加文件夹”，选定目录，在[授权表单](docs/screenshots/permissions-2.7.png)确认名称和权限。取消不会建立来源。也可以直接点“体验样例库”。
3. 选择“全部”“文件名”或“正文”并输入关键词。清空关键词可列出文件。“全部”合并文件名和正文的匹配结果。右侧显示所选文件的属性和命中段落，暂不渲染原文版式和图片。
4. 点击“筛选”叠加位置、类型、修改时间和大小条件。个人库按来源名称筛选位置。近 7 天含今天，按本机日历计算，大小分界为 1,048,576 字节。点击“最新修改”切换排序。Ctrl+F 选中查询文字，左上角 FindMe 返回首页。

首页第 4 个气泡“文件管理”进入当前库的工作区概览。左下角“文件查找”返回查找页。首页输入框已接入可选的自然语言搜索。复原快照和建立快照只保留入口。

内置照片按 [Unsplash 许可](https://unsplash.com/license)使用，分别为 Aditya Chinchure 的[山间静湖](https://unsplash.com/photos/m7CZ2o_3YQA)和 Spencer DeMera 的[远山草坡](https://unsplash.com/photos/6A75BzBaMWU)。

## 自然语言搜索

1. 在首页输入“帮我找我的计算机网络实验报告”，按 Enter 或点箭头直接进入[智能搜索](docs/screenshots/smart-4.4.9.png)。从“文件查找”进入时默认普通搜索，点搜索栏中的“智能”即可切换，两个模式共用结果列表。
2. 默认离线。即使文件名没有课程全称，也会尝试查找“计网”目录、相关工作区分类和标签，以及授权正文中的 TCP、Wireshark、VLAN 等线索。结果显示匹配理由，主题和用途同时匹配的文件优先。内置词表只覆盖少量课程和用途。
3. 从首页右下角的齿轮进入[AI 助手](docs/screenshots/settings-ai.png)，开启总开关，选择模型，输入自己的 API Key 并点“验证并保存”。验证只发送固定示例，验证与正式请求都可能产生费用。开启“智能搜索”时可以选择“仅发送搜索词”或“允许分析文件”。首页提交或智能模式按回车会直接发送查询文字和固定任务说明，不再逐次确认。请勿在查询中输入敏感信息。
4. 输入、切换模式、移除条件标签和调整筛选只在本地执行。可在“筛选”中修改类型和日期，最近天数含今天。云端请求失败时保留本地结果，编辑查询后旧回复不再生效。已经发送的文字无法撤回。
5. 模型、开关与确认过的授权自动保存到个人库的 ai.properties。关闭总开关暂停云端功能，保留选择。关闭单项功能同时撤销该项文件授权。修改密钥时可以选择“在此设备上记住密钥”，由 Windows 凭据管理器按当前账号和文件库目录保存，取消后验证保存会删除设备凭据。移库或删除个人数据前，请从“数据与隐私”删除密钥。
6. 可在“数据与隐私”切换“搜索时分析文件”，默认关闭。首次评审最多 10 份，缺少明确推荐且模型提出新主题词时可补查一次，最多追加 5 份。每次提交总计最多 3 次请求。每批发送查询、临时编号、处理过的文件名、末级子目录和每份至多 400 字的授权正文命中片段。仅文件信息权限的文件仍可发送名称和末级子目录。会尝试遮盖常见学号、姓名、邮箱和路径，仍可能遗漏敏感内容。涉及机密资料时请保持关闭。
7. 可试“找一份计算机网络实验报告，排除Java”。排除词用于文件名、目录及授权正文。等待时可先看本地结果。评审后优先保留文件名包含完整标题或同时命中主题和用途的结果。即使模型漏选或未送审，[同名的多个版本](docs/screenshots/name-4.4.10.png)也能直接看到。点结果列表下方的“展开其他可能结果”查看其余候选，再点“收起其他可能结果”恢复。没有可靠匹配时也可展开。

遇到云端故障时仍可查本地索引。请求尚未完成时，连续提交同一搜索只启动一次。桌面端各功能的请求启动间隔至少 0.5 秒，连接超时 8 秒，单次网络请求上限 25 秒。限流或余额不足时暂停 15 秒，网络及服务异常时暂停 5 秒。鉴权失败后请检查密钥并重新保存设置。批量整理遇到上述错误时停止本批，保留已完成项，恢复后可重试失败项并继续整理未分类文件。不会自动重发已失败的请求。

截图与开发验证使用模拟模型及自建样例，真实模型提取的条件可能不同。接口约定见[云端 AI 与自动分类](docs/自动分类接口.md)。

## 操作搜索结果

在[文件查找页](docs/screenshots/search-3.3.png)选择一项结果，可双击、使用右侧详情底部的按钮，或右键选择操作。悬停在结果行上可查看完整路径。类型图标取自 Windows 的文件关联，无法取得时显示扩展名。

| 操作 | 快捷键 |
|---|---|
| 从搜索框进入结果列表 | ↓ |
| 切换选中文件，首项再向上返回搜索框 | ↑ / ↓ |
| 使用系统默认应用打开文件 | Enter |
| 在资源管理器中打开所在位置并选中文件 | Ctrl+Enter |
| 复制完整路径 | Ctrl+C |
| 复制含扩展名的文件名 | Ctrl+Shift+C |
| 返回搜索框并选中关键词 | Ctrl+F |

文件操作快捷键只在结果列表获得焦点时生效。在输入框中按 Enter 立即搜索，Ctrl+C 仍然复制所选文字。排序时保留当前选择。

**打开前检查**　每次操作都复核当前授权、索引记录、文件属性和可读性。若文件已删除、移动、变更或来源暂停，界面会提示重新选择或刷新。只授予文件信息权限时，FindMe 不索引该文件的正文，仍可由用户主动选择交给外部程序打开。常见程序、脚本和快捷方式会在打开前要求确认，按 Esc 可取消。确认依据扩展名，无法判断文件是否可信。外部程序可能修改原件。

**样例文件**　样例库也能试用打开、定位与复制功能。程序退出时清理临时文件，请勿将编辑后的作业保存在样例目录。若复制作业路径，请切回个人库。

## 用样例体验整理

1. 打开“文件查找”，点“体验样例库”。已添加来源时，点击左下角库名，再点“切换到样例库”。
2. 搜索“课程设计”，选中定稿目录下的 `课程设计说明.txt`。点击结果列表上方的“整理”，再点“开始查重”。[两份精确副本](docs/screenshots/duplicates-3.1.png)应在同一组。
3. 切换到“相似版本”，点“开始比较”。[初稿的正文相似度为 81%](docs/screenshots/versions-3.2.png)，备份与定稿字节相同，单独计入排除的副本。
4. 选中初稿，点“加入工作区…”，输入“本周待交”，点“新建工作区”，再点“加入此工作区”。用同样的方式加入定稿。[工作区里可以同时看到两份文件](docs/screenshots/workspace-3.3.png)。移出其中一份，回到搜索结果后原件仍在。

样例库和个人库完全分开。样例工作区在本次运行期间保留，退出即清理。需要长期保存时，请在“我的文件库”创建工作区。

## 查重和相似版本

两种比较都由用户手动启动，只处理当前搜索结果。可以先用关键词、位置和文件类型缩小范围，或清空关键词、重置筛选来检查整个当前库。比较在本地后台进行，点击“取消”或关闭面板可以停止。中途变更的文件会被跳过或提示重查。失败项列在末尾，悬停查看路径和原因。

| 操作 | 比较方式 | 如何理解结果 |
|---|---|---|
| 精确查重 | 仅检查有正文权限的普通文件，包括无扩展名文件和非文档。先按大小分组，再分块计算 SHA-256，最后逐字节复查 | 同组文件的字节完全相同。空文件也可同组。摘要只在本轮内存中使用，不自动删除任何文件 |
| 相似版本 | 在查找页选中一份文档，右键“查找相似版本”。将其与结果中其他已授权的 TXT、PDF、DOCX 逐份比较 | 按得分从高到低显示达到 70% 的候选。排除与基准文件字节完全相同的副本。即使是 100%，格式和插图也可能不同 |

相似度使用提取出的正文。忽略空白、标点和大小写，每连续三个字母或数字（含汉字）构成一个片段。每种片段按两边出现次数的较小值计入重合数。得分为 `200 × 重合数 ÷ 两份文档的片段总数`，取整数。任一方少于 20 个有效字符或 12 种不同片段时不推荐。单份文档沿用 16 MiB、100 万字符上限，不识别扫描版图片。分数供人工复核，无法证明谁是原稿或哪份更新。

## 任务检索与概览

查看临时样例库的桌面截图　[任务检索](docs/screenshots/workspace-task.png) · [工作区概览](docs/screenshots/workspace-overview.png) · [批量选择](docs/screenshots/workspace-picker.png)

- 首页输入“我要准备明天的 Java 课设答辩”或“我要复习计算机网络期末考试”，进入工作区的智能推荐。输入“帮我找实习证明”仍进入文件查找。首页按常见动词判断入口，若未识别，可从工作区概览顶部直接提交任务。
- 智能推荐优先列出可补充的资料。点方框或整行勾选，已加入的文件显示对勾，点“管理”才能编辑分类和标签。“全选推荐”不包含“其他可能结果”，后者可以单独查看并逐份选择。另存为新工作区会包含推荐中已有的资料和勾选的文件，原工作区不变。
- 页面区分本地推荐、AI 解析、本次 AI 复核与沿用已有复核。主动回车提交任务才按授权请求模型。刷新时重新核对本地索引，只对同一工作区、同一任务、文件属性仍相符的候选复用本次运行中的判断。新命中按本地规则处理。
- 自动发现按本次运行中提交过的任务或工作区名称查询本地索引。主动提交时沿用智能搜索与文件分析授权，未开启云端时使用本地词表。已启用智能整理和新增文件自动分类的工作区，加入文件后仍会触发自动归类。
- 概览展示最近在工作区成功打开的文件、相关资料和待复核的导出变化。星标只影响当前工作区。最近活动汇总当前可见文件最近一次打开、加入、原件修改和导出时间，最多 50 条。卡片按格式展示，点击可管理或打开原件。
- 工作区标题栏随视图切换用途。概览与智能推荐中按回车提交任务，全部文件、分类和标签页实时筛选文件名，添加页筛选文件名或目录。智能整理、任务分栏、导出仍在“全部文件”内。

## 虚拟工作区

从首页选择“文件管理”。首次使用时点击“新建工作区”，输入 1 至 40 个字符。之后用顶部下拉框切换工作区，旁边的“•••”可新建、重命名或确认删除。在概览或侧栏点“添加文件”即可从授权库连续勾选。也可在查找结果上右键点“加入工作区…”，选定目标后点“加入此工作区”，再点“进入管理页”。查重和版本提示中的每份结果也可以单独加入。仅有文件信息权限的文件同样可以加入。

批量添加时可直接勾选或按 Shift 连选。更换关键词、翻页、进入文件夹都保留选择。“已选”汇总来自推荐和手动挑选的资料。全选覆盖当前筛选结果的所有页，勾选文件夹只包含当前索引中已授权且匹配的后代文件，不会持续同步目录。已加入的路径自动跳过，同名不同路径可分别加入。成功后可在概览撤销本批新增关联，撤销不会删除原件或新建的工作区。任务文字和未提交清单仅保留在本次运行中。

1. 在[分类清单](docs/screenshots/workspace-3.4.png)左侧点击分类旁的“＋”，创建“代码与数据”。用该分类旁的“•••”新建子分类“Java 源码”。每个文件在一个工作区内最多选一个分类，选择父分类可以一起查看子分类文件。顶部可按文件名筛选。
2. 在“工作区标签”下新建“答辩要用”，在“全局标签”下新建“本周待交”。点击文件或选中后按 Enter，在弹窗中选分类、勾选多个标签，点击“完成”。拖到分类可改归属，拖到标签会追加标记。
3. 点击[任务分栏](docs/screenshots/board-3.4.png)，按标签查看当前工作区。多标签文件可同时出现在多列。拖到其他标签列会保留原有标签，取消勾选可移除标签。
4. 侧栏的全局标签汇总同一库中所有工作区的相关文件。标记只作用于所选的工作区关联，同一路径在两个工作区都打标时显示两条，分别标明工作区。删除全局标签会清除各工作区中该标签的所有标记。

默认离线。未开启自动分类时新文件保留在“未分类”。开启后仍可手动改分类，手动清空分类也会受到保护。

- 同一文件可属于多个工作区，同一工作区内按来源和相对路径去重。工作区内可以打开、定位、复制路径或移出文件。移出只解除当前关联，删除工作区也会保留磁盘原件。
- 编辑后原路径不变，索引更新后显示新的文件信息。来源暂停、离线或子目录临时不可访问时暂时隐藏相关条目，恢复且重新收录后可见。移除来源、排除路径或扫描确认路径消失会解除相应关联。
- 当前按路径关联。移动、改名后需重新加入。若原路径在两次扫描间直接换成另一份文件，工作区会跟随该路径。删除父分类会同时删除子分类，相关文件回到“未分类”，保留标签和工作区关联。

## 工作区智能整理

1. 进入[设置 → AI 助手](docs/screenshots/settings-ai.png)，配置密钥，单独开启“智能整理”。无需启用搜索。首次可先在工作区关闭“新增文件自动归类”，只用少量样例试验。
2. 进入“文件管理”，新建时可填写整理要求，例如“先按课程分类，再区分实验报告与课程作业”。已有工作区用[智能整理](docs/screenshots/filing-panel-4.5.png)修改要求，最多 500 字。要求与工作区开关在本机保存。两个开关初始勾选，只有本次运行已经授权云端整理才会发送请求。
3. 还没有分类时，点“生成分类方案”。系统最多取最近修改的 60 个文件名、已有分类和要求生成草稿。点击底部提示打开[方案](docs/screenshots/filing-plan-4.5.png)。每行一个路径，可改名或删行，斜杠分隔两级。同名路径合并，已有分类保留。确认前不写入。默认随后整理未分类文件，可取消勾选。
4. 已有分类时，从查找页或管理页加入文件都能自动排队。“整理未分类”跳过已在等待确认的文件。“重新整理”也处理之前自动归类的文件。手动选择和手动清空均跳过。点底部进度可取消剩余请求。退出后队列和未应用的草稿清除，已提交的分类保留。再次授权后可整理剩余文件或点“重试失败项”。
5. 查看[归类结果](docs/screenshots/filing-done-4.5.png)。模型给出明确建议时自动归类。打开侧栏[待确认](docs/screenshots/filing-review-4.5.png)可采纳、忽略或手动调整。忽略会保留并锁定现有分类。无匹配时保留原状。AI 内容标签在当前工作区独立显示，不自动加入任务分栏。
6. 从“智能整理”进入“整理记录与撤销”。可逐份撤销仍有效的自动归类、采纳或忽略，恢复之前的分类和归类方式，去掉该次新增的标签关联。不会删除分类树和标签定义。后续有人工调整时旧操作不可撤销。移出文件时清理相关记录。

**数据与费用**　普通归类发送处理过的文件名、格式、字节数、修改时间、分类编号及名称、整理要求与标签开关。难以判断时，只有在“数据与隐私”中开启“整理时补充正文”才可能发末级子目录和至多 400 字的正文片段。正文还要求来源授权且格式可解析。每份最多两次请求，另有方案请求。文件名和正文的规则脱敏可能遗漏信息，分类名称与整理要求按原文发送。不要在要求中填写敏感信息。已经发送的请求无法撤回。

## 整理与导出

1. 从“文件管理”打开工作区。可先在侧栏选分类或标签，或按文件名筛选。点击右上角“导出”，在[导出选项](docs/screenshots/export-3.5.png)中选择当前结果或整个工作区，勾选要保存的文件。全局标签的当前结果可包含多个工作区，同一原件的不同关联会分别导出。
2. 选择按分类、按标签或平铺，再选文件夹或 ZIP。按分类会保留两级目录。多标签文件会在每个标签目录各复制一次。未分类、无标签的文件放到对应的默认目录。平铺时所有文件放在同一层。
3. 点“预览清单”，检查[输出路径、份数和压缩前大小](docs/screenshots/export-preview-3.5.png)。仅有文件信息权限的文件会跳过。如需导出，请先在文件来源管理中调整正文权限。点“上一步”可以修改选择。
4. 点“选择位置并导出”，选择已有的父目录。程序新建文件夹或 ZIP，不覆盖同名输出。重名自动加 ` (1)` 等编号。文件失效或权限改变时跳过该项，完成后列出原因。建议保存到索引范围外，避免副本再次进入搜索结果。

ZIP 在目标位置临时存放未压缩副本和压缩包，需要为两者预留磁盘空间。导出的副本独立保存，后续修改原文件不会同步到副本。

## 导出复核

打开工作区或来源索引更新时，程序自动核对当前工作区中每份原件最近一次成功导出时的属性。点击侧栏的[导出复核或待复核数量](docs/screenshots/alerts-3.6.png)可立即重新检查，选中一项可看[原路径、导出位置和时间](docs/screenshots/review-3.6.png)。同一次导出产生多个标签副本时合并为一条，列出其中一条路径及副本数。

- **原件已变更** 表示大小、创建时间或修改时间发生变化。**原路径不存在** 可能由移动、改名或删除引起。两类都计入待复核数量。
- **暂无法核对** 表示来源离线或路径无法访问。暂停来源后暂时隐藏记录，恢复后可重新核对。撤销来源、排除路径或删除工作区会清理相应记录。
- **标记已复核** 会记住本次看到的状态。后续出现不同变化会再次提醒。需要新副本时重新导出即可，历史文件夹和 ZIP 保持原样。

检查仅读取原件属性，不读取正文或比对导出副本。属性全部相同的内容替换无法识别。提醒显示在工作区内。

## 命令行验证整理

执行 `java -jar .\target\findme.jar organize-demo`。程序临时创建四份 TXT，演示一份只允许读取文件信息的副本如何被跳过，再将修订稿加入工作区，重新打开数据库验证并移出。预期输出如下。

```json
{"status":"ok","metadataOnly":1,"duplicateGroups":1,"duplicateFiles":2,"similarVersions":1,"savedLinks":1,"remainingLinks":0,"originalIntact":true}
```

## 管理文件来源

点击文件查找左下角的库名，打开[文件来源面板](docs/screenshots/sources-2.8.png)。右上角可添加来源，每个来源右侧的“•••”提供以下操作。

| 操作 | 结果 |
|---|---|
| 立即刷新 | 核对当前来源所有获准访问的文件，补上遗漏的变化。也可点“全部刷新” |
| 重建索引 | 重新扫描该来源，按权限重新解析全部支持的正文，适用于结果仍有遗漏的情况 |
| 修改名称与权限 | 单独改名沿用原索引。更改权限或排除规则后清除旧记录，按新规则重新扫描启用的来源 |
| 暂停使用、恢复使用 | 暂停时保留名称、路径与规则，清除文件记录和正文索引。恢复后重新扫描 |
| 移除来源 | 二次确认后撤销授权并清除该来源的本地记录和索引，磁盘上的原件保留 |

**授权范围**　默认“仅文件信息”，可按需改为“文件信息及正文”。展开“排除与子目录权限”可排除文件、目录或单独授权子目录。默认跳过 `.git`、`.idea`、`node_modules`、`target`。来源之间不能互相包含，也不能与本地库目录互相包含。建议先选独立的小文件夹试用。

**更新状态**　绿色圆点表示正在监听，旁边显示最近一轮的新增、修改和移除数量。移动或改名按移除旧路径、添加新路径计算。部分文件失败时点失败项数查看路径和原因，其他成功项仍可搜索。失败明细仅保留在当前会话。

**项目版保存和退出**　请从同一工作目录启动。个人库保存在 `data/library/`，包含 `index.db`、已授权的本地正文索引和关闭偏好 `settings.properties`。正常退出后仍可查询已完成的索引。关闭窗口默认完全退出，支持托盘时可在“设置 → 通用”中启用“关闭后留在系统托盘”。双击托盘图标恢复窗口，右键菜单可打开或退出。构建前请先完全退出。

**样例演示**　在来源面板底部切换到样例库。首次进入时生成 10 份临时 TXT、DOCX 和 PDF，与个人库分开存放。默认按正文查“线程池”命中 5 份。改为“线程池 复用”只命中定稿第 2 段。按文件名查“实验报告”得到初稿、定稿和归档各一份，归档只允许查询属性。正常退出时清理临时样例、数据库和索引。

## 验证自动更新

1. 新建独立的测试文件夹，添加为来源，选择“文件信息及正文”。在查找页输入“课程答辩”，保持搜索框不动。
2. 在该目录下新建子目录，保存一份包含“课程答辩”的 TXT。稍等片刻，[命中结果和来源统计](docs/screenshots/update-2.8.png)会自动变化。修改文字、移动文件、删除文件，检查结果能否跟随。
3. 暂停来源后，原命中消失。暂停期间添加另一份含关键词的文件，恢复使用后会检索到它。勾选保留在托盘后，关闭窗口仍会继续更新。
4. 完全退出 FindMe，修改测试文件，再从同一工作目录启动。首页出现后即开始检查，进入查找页即可查询。未添加来源时不会扫描个人目录。

**更新范围**　每次启动检查文件路径、大小、创建和修改时间。正常运行时合并短时间内的通知，优先核对变动文件或子目录。未变文件复用已有的正文索引。升级 2.7 的正文库时首次需要重新建索引，之后可以增量更新。中途退出、上次未完整刷新或索引无法打开时也可能重建。

**异常处理**　来源离线期间保留原记录并从查询中跳过，每 5 秒核对已启用来源的根目录，恢复后自动补查。监听不可用时显示提示，每 30 秒尝试恢复并检查文件变化。Windows 使用 JDK 的 `FILE_TREE` 递归监听扩展，编译时可能出现非标准 API 警告。操作系统可能合并或遗漏通知，遇到漏项可先点“立即刷新”。程序退出期间若文件被替换且大小和时间完全不变，可用“重建索引”重新读取获准访问的正文。

## 演示同名报告的正文检索

在项目根目录打开 PowerShell。已有 `target/findme.jar` 时可以直接执行第二行。首次构建需要下载 Maven 和依赖，本机已有全部依赖时可使用 `.\mvnw.cmd -o clean verify`。

```powershell
.\mvnw.cmd clean verify
java -jar .\target\findme.jar search-demo
java -jar .\target\findme.jar search-demo "线程池 复用"
```

[检索演示](src/main/java/org/findme/cli/SearchDemo.java) 每次创建三份同名的 `实验报告.txt`。三份都允许查文件名，只有初稿和定稿允许读正文。程序完成扫描、建索引，再重新打开数据库执行查询，退出时清理本次临时样例、数据库和索引。可传一个关键词字符串，多个词用空格分开并整体加引号。该参数仅作为查询文字使用。

| 输入 | 预期命中 |
|---|---|
| 不传参数，默认“线程池” | 定稿第 2 段和初稿第 1 段，定稿排在前面 |
| `"线程池 复用"` | 只有定稿第 2 段 |
| `"JAVA"` | 定稿第 1 段，保留原文中的大小写 |
| `"仅授权"` | 空数组。这个词只在未授权读取正文的文件里 |

最后一条命令的预期输出为一行 JSON。

```json
{"status":"ok","byName":3,"indexed":2,"hits":[{"path":"定稿/实验报告.txt","number":2,"html":"<mark>线程池复用</mark>了工作线程，减少了创建开销。"}]}
```

`byName` 是按文件名和属性找到的文件数，`indexed` 是成功收录正文的文件数，`hits` 是正文命中列表。终端直接显示高亮标记。[ParagraphHit](src/main/java/org/findme/search/ParagraphHit.java) 同时提供原文和预览片段。`highlightedHtml()` 先定位所有命中，合并交叠或相邻区间，转义原文中的特殊字符，只添加 `<mark>` 标签。

## 离线检索

[SearchService.byName](src/main/java/org/findme/search/SearchService.java) 查询最近保存的文件名（含扩展名），忽略大小写。空格分开的词都要命中，标点按原样匹配。输入“实验 报告”能找到 `Java实验报告.docx`，不会命中 `实验/报告.pdf`。空查询列出全部文件。结果按修改时间从新到旧排列，时间相同时按完整路径排序。

可给 `byName` 传入 [SearchFilter](src/main/java/org/findme/search/SearchFilter.java)。扩展名允许多选，`PDF` 和 `.pdf` 等效，空集合不限类型，`Set.of("")` 表示无扩展名。文件大小以字节为单位，含两端。修改时间包含起点，不含终点，两端都可传 `null` 表示不限。所有筛选条件同时生效。

## 正文提取

[ContentReader](src/main/java/org/findme/search/ContentReader.java) 只对有 `CONTENT` 权限的 TXT、PDF 和 DOCX 打开输入流，读取前后复查属性。[DocumentExtractor](src/main/java/org/findme/search/DocumentExtractor.java) 优先按 UTF-8 读取 TXT，支持 UTF-8 BOM，无 BOM 且解码失败时尝试 GB18030。PDF 与 DOCX 用 [Apache Tika](https://tika.apache.org/) 解析，不做 OCR 或递归附件解析。纯图像 PDF 可能没有可检索的文字。

本轮限制单文件 16 MiB、正文 100 万个 Java 字符。按提取结果的非空行分段，去除两端空白。PDF 换行由版面决定，段号不等于页码。用 `.\mvnw.cmd "-Dtest=DocumentExtractorTest,ContentReaderTest" test` 验证。

## 正文索引与授权变化

扫描完成后，调用 `SearchService.rebuild(来源编号)` 为该来源建立 [Lucene](https://lucene.apache.org/core/) 索引。返回已收录文件数、段落数、跳过数和每个失败项的路径及原因。文件损坏时继续处理其他文件，索引写入失败则放弃本次提交。

- `byContent("线程池 结果")` 查找同时包含这两个词的段落，`byContent("线程池", "实验报告", filter)` 还会限制文件名和文件属性。正文查询上限 256 个 Unicode 字符，空查询不返回段落。
- [ParagraphIndex](src/main/java/org/findme/search/ParagraphIndex.java) 逐字符索引并记录位置，词内字符须连续出现，词与词之间不限顺序。每个非空段落单独保存，返回文件路径、从 1 开始的段号和原文。重新打开数据库可直接查询，无需重新解析正文。
- 桌面个人库通过 `SearchService.prepareUpdate` 在独立目录中准备下一版本，复用已提交的 Lucene 索引文件。优先用硬链接复用不可变的索引段，系统不支持时复制索引文件。此过程不对个人文件创建链接。SQLite 事务同时提交文件记录变化和索引版本。撤销或改变授权后旧版本失效，查询返回前会复核版本。命中文件已删除、属性已变或无法访问时隐藏旧段落。
- 索引包含可还原的正文，保存在本地数据库旁的 `数据库文件名.lucene-版本号` 目录，不应分享或提交。旧版本在数据库提交后清理，文件占用等异常可能导致残留并写入日志。没有加密或安全擦除保证。

## 一分钟演示第一阶段

在项目根目录打开 PowerShell。本机使用 JDK 25，编译目标为 Java 21。首次构建需要联网下载 Maven 和依赖，无需另装 Maven 或 SQLite。已有 JAR 时可直接运行第二条命令。

```powershell
.\mvnw.cmd clean verify
java -jar .\target\findme.jar scan-demo
```

预期输出为一行 JSON。

```json
{"status":"ok","saved":3,"skipped":1,"revokedSourceFiles":0,"otherSourceFiles":1}
```

[演示程序](src/main/java/org/findme/cli/ScanDemo.java) 临时创建“课程资料”和“下载”两个来源。前者包括两份不同目录中的同名报告和一份排除的私人笔记，后者只有一个 `README`。重新打开数据库后能找到 3 个文件，排除 1 个。撤销“课程资料”后，该来源的记录归零，“下载”仍有 1 条。

命令不接受目录参数。每次使用全新的临时样例和数据库，最后清理本次样例，运行日志保留在 `logs/findme.log`。已有 Maven 缓存时可用 `.\mvnw.cmd -o clean verify` 离线验证。

## 授权规则

[ScanSource](src/main/java/org/findme/access/ScanSource.java) 表示一次明确添加的文件来源。默认只读取基本信息。子目录可以单独设置权限，但手动排除的目录及其子项、单个排除文件均不可访问。所有规则使用相对来源的路径。

| 设置 | 结果 |
|---|---|
| `NONE` | 停用整个来源 |
| `METADATA` | 仅读取基本信息 |
| `CONTENT` | 允许本地正文处理和手动查重。目录扫描本身仍只读属性 |
| `skipDefaultDirectories` | 默认跳过来源内的 `.git`、`.idea`、`node_modules`、`target` 目录，可按来源关闭。同名普通文件保留 |

[AccessPolicy](src/main/java/org/findme/access/AccessPolicy.java) 选择最近的目录权限，同时检查上级排除项。单文件读取和目录扫描都需要传入来源，扫描器会在处理等候中的路径时复查父目录。

## 来源与文件信息存储

[ScanRepository](src/main/java/org/findme/storage/ScanRepository.java) 使用独立的 SQLite 数据库。来源根目录不能互相包含，避免重复扫描和绕过排除项。注册同一配置沿用原编号，修改配置会分配新编号、清除旧记录，需要重新扫描。

| 表 | 用途 |
|---|---|
| `sources` | `id` 唯一标识一次授权配置，`root` 为根目录，`level` 为权限，`skip_defaults` 为默认目录过滤开关 |
| `source_profiles` | 桌面来源的显示名称、用户选择的权限和完整刷新时间。暂停时 `sources.level` 置为 `NONE`，保留 `configured_level` 供恢复时使用 |
| `source_rules` | `source_id` 关联来源，`path` 存放相对路径，`level` 为子目录权限或表示排除的 `NONE` |
| `indexed_files` | `source_id` 与相对路径 `path` 共同标识一个文件。另存字节数 `size_bytes` 和创建、修改时间 `created_at`、`modified_at` |
| `snapshots` | 每个成功扫描的来源对应一个唯一版本，供正文索引和查询校验 |
| `workspaces` | 库内唯一的工作区编号和名称，独立于单个来源 |
| `workspace_files` | 工作区编号、来源编号和相对路径构成联合主键，保存分类、归类方式及修订标记 |
| `categories` | 工作区内的两级分类，顶层分类的父编号为空 |
| `tags`、`file_tags` | 标签定义及文件关联的多对多标记，标签的工作区编号为空时全局可用 |
| `export_files` | 每份成功副本的导出时间、目的地、内部路径、来源及原件属性及复核状态。撤销来源或删除工作区时清理 |

命令行演示整批替换当前来源的文件记录。桌面端按路径删除旧行、添加或更新有变化的记录，写入失败会回滚。移除来源时通过外键删除相关记录，保留工作区本身和磁盘原件。

## 后台扫描与撤销

命令行演示通过 [ScanService](src/main/java/org/findme/scanner/ScanService.java) 提交整批扫描任务。桌面端由 [SourceController](src/main/java/org/findme/service/SourceController.java) 调度增量任务，最多并行处理两个来源。同一来源在更新期间收到的新通知会在下一轮集中处理。提交前复核授权编号和已有版本。

- 根目录无法访问时，刷新任务报告失败，保留上次成功的记录。个别子项失败时，保存本轮成功项，并返回失败清单。
- 修改权限或停用来源时，旧编号失效。重新授权后必须重新扫描。
- 撤销会取消任务并删除来源、规则及关联文件记录。通过服务查询旧编号返回空列表。已取消的任务即使延迟结束，也不能覆盖新任务的结果。

整个扫描过程只读文件属性。扫描器会复核父级路径，但路径检查和实际操作分开执行，仍存在并发替换目录的时间窗口。

## 验证目录扫描

在项目根目录的 PowerShell 中运行以下命令。JUnit 会新建和清理临时目录，不需要提供个人文件。

```powershell
.\mvnw.cmd "-Dtest=DirectoryScannerTest" test
```

[DirectoryScanner.scan](src/main/java/org/findme/scanner/DirectoryScanner.java) 逐层检查来源路径，进入所有获准访问的普通子目录。每次扫描返回一个独立的 [ScanResult](src/main/java/org/findme/model/ScanResult.java)，结果不保证排列顺序。

| 结果 | 收录内容 |
|---|---|
| `files` | 所有成功读取属性的普通文件。同名文件按不同路径分别保留，无扩展名文件也保留 |
| `skipped` | 排除项、符号链接、Windows 目录联接和其他特殊条目 |
| `failures` | 扫描中已消失或无法访问的子项，每条包含路径和原因。其余条目继续处理 |

根目录不存在、不是普通目录或无法列出时直接报错。空目录会成功返回三个空列表。测试中的“课程 资料”目录含两份不同位置的同名报告、一个视频和一个无扩展名文件，预期共返回 4 条记录，目录外的样例不会被收录。

## 验证单文件读取

在项目根目录的 PowerShell 中运行以下命令。测试会创建临时样例，无需指定个人文件。

```powershell
.\mvnw.cmd "-Dtest=FileMetadataReaderTest" test
```

[FileMetadataReader.read](src/main/java/org/findme/scanner/FileMetadataReader.java) 接收来源和文件路径，返回 [FileMetadata](src/main/java/org/findme/model/FileMetadata.java)，包含绝对路径、原始文件名、扩展名、字节数、创建时间和最后修改时间。它只读取文件属性，不读正文、不算哈希、不写入数据库。

| 样例文件名 | 返回的扩展名 |
|---|---|
| `Java 实验报告.DOCX` | `docx` |
| `课堂录屏.MP4` | `mp4` |
| `资料备份.TAR.GZ` | `gz` |
| `README`、`.gitignore` | 空字符串 |

单文件读取器拒绝目录和链接，并复核父级路径。系统没有创建符号链接的权限时，对应测试会显示为跳过。

## 运行数据库自检

以下命令使用独立的自检数据库，连续运行可核对程序重启前后的结果。

```powershell
java -jar .\target\findme.jar check
java -jar .\target\findme.jar check
```

首次使用空的数据目录时，预期依次看到以下两行。

```text
{"status":"ok","sample":"CREATED"}
{"status":"ok","sample":"VERIFIED"}
```

`CREATED` 表示刚写入样例并读回成功。`VERIFIED` 表示数据库里已经有同一条记录，内容与预期一致。以后在同一目录启动通常会直接看到 `VERIFIED`。重新打包不会清掉这条记录。

## 找到运行记录

项目版数据库和日志的位置取决于**启动命令所在的目录**。从项目根目录运行时，桌面个人库保存在 `data/library/`，数据库自检样例保存在 `data/self-check.db`，日志写到 `logs/findme.log`。日志和数据库都不会提交到 Git。

```powershell
Get-Content -LiteralPath .\logs\findme.log -Encoding UTF8 -Tail 20
```

| 退出码 | 含义 | 排查办法 |
|---|---|---|
| 0 | 自检或演示通过 | 对照上面的预期输出 |
| 1 | 自检或演示失败 | 在日志中找最近的 `ERROR` 和异常原因，再找首个含 `org.findme` 的堆栈行，用文件名和行号定位 |
| 2 | 命令或参数不对 | `desktop`、`check`、`scan-demo`、`organize-demo` 不带参数。`search-demo` 可带一个不超过 256 个字符的查询字符串 |

在 Java 命令后立即输入 `$LASTEXITCODE` 可以看到退出码。打包后可以离线运行 JAR。仅运行测试可用 `.\mvnw.cmd test`。

## 从哪里读代码

### 先跟一次普通文件搜索

1. 在 [SearchPage.java](src/main/java/org/findme/desktop/SearchPage.java) 找到回车事件和 `search(boolean preserve)`。页面读取输入框、搜索范围与筛选项，把参数交给 `SearchController.search`。
2. [SearchController.java](src/main/java/org/findme/service/SearchController.java) 把任务放到后台线程，按当前模式选择样例库或个人库。每次查找都有编号，较早的结果即使晚到也会被丢弃。
3. 个人库查询进入 [LibrarySearch.java](src/main/java/org/findme/service/LibrarySearch.java) 的 `personal`，按可用来源限定范围，再由 [SearchService.java](src/main/java/org/findme/search/SearchService.java) 查询文件名和正文。
4. 页面通过 `Platform::runLater` 接收结果，交给 [SearchResults.java](src/main/java/org/findme/desktop/SearchResults.java) 显示。可以对照 [SearchControllerTest.java](src/test/java/org/findme/service/SearchControllerTest.java) 看测试怎样在不打开窗口的情况下模拟结果晚到。

`desktop` 负责控件、交互和界面更新。`service` 负责跨步骤的业务流程，不依赖 JavaFX。`access`、`scanner`、`search`、`storage` 和 `workspace` 分别保留授权、扫描、检索、持久化和工作区规则。页面可以直接调用已有的单项操作，例如 `WorkspaceStore.undo`，无需为每个方法再写一层转发。

### 其他入口

用 IntelliJ IDEA 打开项目根目录，按 Maven 项目导入。单文件读取的入口见上方的 `FileMetadataReader.read`。数据库自检涉及以下两个文件。

1. [FindMe.java](src/main/java/org/findme/cli/FindMe.java) 的 `main` 接收命令，按参数打开桌面窗口、执行自检、扫描演示、检索演示或整理演示。
2. [DatabaseCheck.java](src/main/java/org/findme/storage/DatabaseCheck.java) 的 `check` 接收数据库路径。它准备一张表，尝试插入编号 1 的样例，再读回比较。若编号 1 已经存在，插入会跳过，这样才能发现旧值被改过。

| 位置 | 作用 |
|---|---|
| [pom.xml](pom.xml) | 指定 Java 版本、第三方库和打包方式 |
| `mvnw.cmd`、`mvnw`、`.mvn/wrapper/` | 启动固定版本的 Maven，Windows 上使用 `mvnw.cmd` |
| [logback.xml](src/main/resources/logback.xml) | 设置日志文件、编码和行格式 |
| [DatabaseCheckTest.java](src/test/java/org/findme/storage/DatabaseCheckTest.java) | 在独立临时目录中测试，避免改动实际运行数据 |
| [FileMetadataReaderTest.java](src/test/java/org/findme/scanner/FileMetadataReaderTest.java) | 验证单文件的属性、扩展名规则与异常处理 |
| [DirectoryScannerTest.java](src/test/java/org/findme/scanner/DirectoryScannerTest.java) | 验证多层遍历、同名文件、重复扫描、错误汇总和链接处理 |
| [AccessPolicyTest.java](src/test/java/org/findme/access/AccessPolicyTest.java) | 验证权限优先级、排除项和路径边界 |
| [ScanRepositoryTest.java](src/test/java/org/findme/storage/ScanRepositoryTest.java) | 验证重开数据库、更新记录、来源隔离和事务回滚 |
| [ScanServiceTest.java](src/test/java/org/findme/scanner/ScanServiceTest.java) | 验证并发扫描、停用、撤销、重新授权和迟到写入 |
| [ScanDemoTest.java](src/test/java/org/findme/cli/ScanDemoTest.java) | 验证连续演示两次时结果互不影响 |
| [SearchServiceTest.java](src/test/java/org/findme/search/SearchServiceTest.java) | 验证文件名多词检索和组合筛选 |
| [ContentSearchTest.java](src/test/java/org/findme/search/ContentSearchTest.java) | 验证同段检索、分页、权限变化和索引失效 |
| [DocumentSearchTest.java](src/test/java/org/findme/search/DocumentSearchTest.java) | 验证 PDF、DOCX、损坏文件与重开数据库后的高亮 |
| [KeywordHighlighterTest.java](src/test/java/org/findme/search/KeywordHighlighterTest.java) | 验证跨词交叠、重复出现、表情符号和 HTML 转义 |
| [SearchDemoTest.java](src/test/java/org/findme/cli/SearchDemoTest.java) | 验证授权范围和同名报告的命中段落 |
| [FindMeDesktop.java](src/main/java/org/findme/desktop/FindMeDesktop.java) 与 [界面样式](src/main/resources/org/findme/desktop/findme.css) | 窗口、首页和文件查找页的入口及外观 |
| [SearchPage.java](src/main/java/org/findme/desktop/SearchPage.java) 与 [SearchController.java](src/main/java/org/findme/service/SearchController.java) | 切换库、后台查询、丢弃过期结果 |
| [LibrarySearch.java](src/main/java/org/findme/service/LibrarySearch.java) 与 [SmartSearch.java](src/main/java/org/findme/service/SmartSearch.java) | 普通搜索与智能搜索的候选筛选和排序 |
| [SmartSession.java](src/main/java/org/findme/service/SmartSession.java) 与 [SmartControls.java](src/main/java/org/findme/desktop/SmartControls.java) | 智能搜索的提交、取消、复核与条件显示 |
| [WorkspaceTasks.java](src/main/java/org/findme/service/WorkspaceTasks.java)、[WorkspaceSelection.java](src/main/java/org/findme/service/WorkspaceSelection.java) 与 [WorkspaceData.java](src/main/java/org/findme/service/WorkspaceData.java) | 任务推荐、跨页选择、工作区数据与预览 |
| [SearchResults.java](src/main/java/org/findme/desktop/SearchResults.java) 与 [ResultCell.java](src/main/java/org/findme/desktop/ResultCell.java) | 结果列表、键盘操作、行复用与详情更新 |
| [ResultActions.java](src/main/java/org/findme/desktop/ResultActions.java) 与 [FileActions.java](src/main/java/org/findme/service/FileActions.java) | 操作菜单、确认与提示、权限和属性复核、默认应用及资源管理器 |
| [FileTypeIcons.java](src/main/java/org/findme/desktop/FileTypeIcons.java) 与 [FileTypeIconsTest.java](src/test/java/org/findme/desktop/FileTypeIconsTest.java) | 异步获取系统文件类型图标，按扩展名缓存 |
| [FileActionsTest.java](src/test/java/org/findme/service/FileActionsTest.java)、[SearchResultsTest.java](src/test/java/org/findme/desktop/SearchResultsTest.java) 与 [LargeSearchTest.java](src/test/java/org/findme/service/LargeSearchTest.java) | 同名路径、失效文件、快捷键、大列表末行与过期查询取消 |
| [SourceManager.java](src/main/java/org/findme/desktop/SourceManager.java) 与 [SourceForm.java](src/main/java/org/findme/desktop/SourceForm.java) | 来源面板、授权表单和排除规则 |
| [SourceController.java](src/main/java/org/findme/service/SourceController.java) 与 [LocalLibrary.java](src/main/java/org/findme/service/LocalLibrary.java) | 后台任务与进度、启动检查、授权变更、增量更新与发布 |
| [SourceWatcher.java](src/main/java/org/findme/scanner/SourceWatcher.java) 与 [FileChanges.java](src/main/java/org/findme/scanner/FileChanges.java) | 监听、合并通知、计算新增修改和移除的路径 |
| [SourceWatcherTest.java](src/test/java/org/findme/scanner/SourceWatcherTest.java) 与 [IncrementalLibraryTest.java](src/test/java/org/findme/service/IncrementalLibraryTest.java) | 目录移动、连续写入、停用与重连、文件变化及正文授权 |
| [IncrementalIndexTest.java](src/test/java/org/findme/search/IncrementalIndexTest.java) 与 [IncrementalSnapshotTest.java](src/test/java/org/findme/storage/IncrementalSnapshotTest.java) | 旧版索引、增量复用、事务回滚和并发更新 |
| [LocalLibraryTest.java](src/test/java/org/findme/service/LocalLibraryTest.java) 与 [LibrarySearchTest.java](src/test/java/org/findme/service/LibrarySearchTest.java) | 验证重启、权限调整、撤销、刷新与查询范围 |
| [CloseBehavior.java](src/main/java/org/findme/desktop/CloseBehavior.java) | 保存关闭偏好，处理托盘恢复与退出 |
| [DemoLibraryTest.java](src/test/java/org/findme/service/DemoLibraryTest.java) | 验证不同范围的匹配、筛选、正文权限和临时目录清理 |
| [ComparisonScope.java](src/main/java/org/findme/search/ComparisonScope.java) 与 [DuplicateFinder.java](src/main/java/org/findme/search/DuplicateFinder.java) | 校验当前结果的授权和索引，确认文件内容完全相同 |
| [VersionFinder.java](src/main/java/org/findme/search/VersionFinder.java) 与 [VersionSimilarity.java](src/main/java/org/findme/search/VersionSimilarity.java) | 读取候选正文，按三字符片段计分，分开处理精确副本 |
| [WorkspaceStore.java](src/main/java/org/findme/storage/WorkspaceStore.java) | 工作区名称、文件关联、权限变动与刷新后的清理 |
| [WorkspaceCatalog.java](src/main/java/org/findme/storage/WorkspaceCatalog.java) | 分类、标签、手动改动与自动归类结果校验 |
| [FileClassifier.java](src/main/java/org/findme/workspace/FileClassifier.java) 与 [ClassificationService.java](src/main/java/org/findme/storage/ClassificationService.java) | 可替换的自动分类接口，加入后归类和批量处理 |
| [FilingQueue.java](src/main/java/org/findme/service/FilingQueue.java) 与 [FilingModel.java](src/main/java/org/findme/ai/FilingModel.java) | 单独授权、后台队列、分层推理与模型回复校验 |
| [FilingStore.java](src/main/java/org/findme/storage/FilingStore.java) 与 [FilingControls.java](src/main/java/org/findme/desktop/FilingControls.java) | 整理要求、分类方案、待确认建议、记录与撤销 |
| [WorkspacePage.java](src/main/java/org/findme/desktop/WorkspacePage.java) 与 [WorkspaceFiles.java](src/main/java/org/findme/desktop/WorkspaceFiles.java) | 独立工作区页面、清单、任务分栏与拖放 |
| [OrganizePanel.java](src/main/java/org/findme/desktop/OrganizePanel.java)、[OrganizedFiles.java](src/main/java/org/findme/desktop/OrganizedFiles.java) 与 [WorkspaceControls.java](src/main/java/org/findme/desktop/WorkspaceControls.java) | 整理面板、结果列表和工作区基础操作 |
| [OrganizeDemo.java](src/main/java/org/findme/cli/OrganizeDemo.java) | 自建样例，验证查重、版本提示和工作区保存 |
| [BubbleMotion.java](src/main/java/org/findme/desktop/BubbleMotion.java) 与 [BubbleMotionTest.java](src/test/java/org/findme/desktop/BubbleMotionTest.java) | 气泡受力和回弹，验证连续切换及不同帧率下的位置 |
| `target/` | 存放构建产物和测试报告，执行 `clean` 时重建 |
| `docs/` | 保存[开发记录](docs/开发记录.md)和 [AI 使用记录](docs/AI使用记录.md) |

完整范围和权限约束见[项目方案](FindMe项目方案.md)。课程提交源码时排除构建产物、所有 JAR、本地数据和日志。
