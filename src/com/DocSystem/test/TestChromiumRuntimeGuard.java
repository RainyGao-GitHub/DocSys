package com.DocSystem.test;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;

/**
 * 护栏：Chromium 二进制管理（安装/分发/打包）的硬约束
 * （口径见 DevAgentControl/CURRENT_STATE_Chromium二进制管理.md，裁定 2026-12-01）。
 *
 * <p>为什么需要它：这套机制横跨四个层面（运行时解析、管理台安装、开发部署、安装包分发），
 * 关键裁定只靠注释守不住，用源码级检查固化下来。
 *
 * <p>检查项：
 * <ol>
 *   <li>自动下载默认必须关闭（docsys.browser.download 默认 false）——私有部署可能无外网；
 *       首次使用自动安装逻辑保留但受此开关控制；</li>
 *   <li>显式安装（管理台/CLI）走 installChromiumBundled：不受开关限制、目标必须是
 *       WEB-INF/browsers 捆绑层、经暂存目录 rename 入位（不允许把半成品暴露成
 *       空的 bundled 目录——那会遮蔽用户级缓存回退层）；</li>
 *   <li>管理台两个端点必须自带登录/超管校验（ajax 请求会被 MyInterceptor 直接放行）；
 *       安装必须在后台 daemon 线程跑（不能占住请求线程）；</li>
 *   <li>PublishDev.bat 必须把 WEB-INF\browsers 加入排除清单（运行时产物不覆盖/不删除）；</li>
 *   <li>build_release.py：Chromium 按平台分发、chrome-headless-shell 必须显式 755、
 *       __dirlock 等运行期文件不入包；.gitignore 必须排除 WebRoot/WEB-INF/browsers。</li>
 * </ol>
 *
 * <p>运行（工作目录必须是工程根 {@code D:/Dev/DocSys}）：
 * <pre>
 *   javac -g -encoding UTF-8 -cp "WebRoot\WEB-INF\classes;WebRoot\WEB-INF\lib\*" -d WebRoot\WEB-INF\classes src\com\DocSystem\test\TestChromiumRuntimeGuard.java
 *   java -cp "WebRoot\WEB-INF\classes;WebRoot\WEB-INF\lib\*" com.DocSystem.test.TestChromiumRuntimeGuard
 * </pre>
 */
public class TestChromiumRuntimeGuard {

	private static int passed = 0;
	private static int failed = 0;

	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Chromium 二进制管理 护栏检查 ===");

		String browserRuntime = read("src/com/DocSystem/agent/browser/BrowserRuntime.java");
		String browserService = read("src/com/DocSystem/agent/browser/BrowserService.java");
		String bussinessController = read("src/com/DocSystem/websocket/BussinessController.java");
		String publishDev = read("Docs/scripts/PublishDev.bat");
		String buildRelease = read("WebRoot/web/sales/docsysReleaseScripts/build_release.py");
		String gitignore = read(".gitignore");
		String sidebar = read("WebRoot/manager/tmpl/sidebar.html");
		String sidebarEn = read("WebRoot/manager/tmpl/sidebar_en.html");
		String mainJs = read("WebRoot/manager/main.js");

		//1) 自动下载默认关闭（裁定3）：默认值必须是 "false"
		String autoInstall = sliceMethod(browserRuntime, "public static synchronized String installChromium(Path home)");
		check("自动下载默认关闭（docsys.browser.download 默认 false）",
				autoInstall.contains("getProperty(\"docsys.browser.download\", \"false\")"));
		check("自动安装不碰捆绑目录（已捆绑时跳过）", autoInstall.contains("已捆绑浏览器目录，跳过自动下载"));

		//2) 显式安装入口：不受开关限制、目标为捆绑层、暂存后 rename 入位
		String bundledInstall = sliceMethod(browserRuntime, "public static synchronized String installChromiumBundled(Path home");
		check("显式安装入口存在", !bundledInstall.isEmpty());
		check("显式安装不受 docsys.browser.download 开关限制",
				!bundledInstall.contains("getProperty(\"docsys.browser.download\""));
		check("显式安装目标为 WEB-INF/browsers 捆绑层",
				bundledInstall.contains("webapp.resolve(\"WEB-INF\")") && bundledInstall.contains("webInf.resolve(\"browsers\")"));
		check("显式安装先查就绪（幂等）", bundledInstall.contains("chromiumExecutablePresent("));
		check("显式安装经 WEB-INF 下暂存目录入位（不产生空 bundled 目录）",
				bundledInstall.contains("createTempDirectory(webInf, \"browsers.part-\")"));
		check("暂存失败/安装失败都清场", countOf(browserRuntime, "deleteRecursively(staging)") >= 1);
		check("CLI 预热入口走显式安装", browserRuntime.contains("installChromiumBundled(root, line -> System.out.println(line))"));

		//3) 管理台端点：自带校验 + 后台 daemon 线程 + 轮询进度
		check("状态端点存在", bussinessController.contains("@RequestMapping(\"/getChromiumStatus.do\")"));
		check("安装端点存在", bussinessController.contains("@RequestMapping(\"/installChromium.do\")"));
		String statusEndpoint = sliceMethod(bussinessController, "@RequestMapping(\"/getChromiumStatus.do\")");
		String installEndpoint = sliceMethod(bussinessController, "@RequestMapping(\"/installChromium.do\")");
		check("getChromiumStatus 自带登录校验",
				statusEndpoint.contains("session.getAttribute(\"login_user\")") && statusEndpoint.contains("用户未登录"));
		check("installChromium 走超管校验", installEndpoint.contains("superAdminAccessCheck("));
		check("安装已就绪时拒绝（幂等）", installEndpoint.contains("已就绪，无需安装"));
		check("安装中复用同一任务（幂等）", installEndpoint.contains("getRunningChromiumInstallTask()"));
		check("安装使用后台线程", bussinessController.contains("startChromiumInstallThread("));
		check("后台线程为 daemon 线程", bussinessController.contains("thread.setDaemon(true)"));
		check("后台线程名固定（便于排查）", bussinessController.contains("\"chromiumInstall\""));
		check("控制器经 BrowserService 走安装（home 解析与 worker 一致）",
				browserService.contains("installChromiumBundled(home, progress)"));
		check("状态含版本与安装位置", browserService.contains("chromiumRevision()") && browserService.contains("chromiumLocation(home)"));

		//4) PublishDev.bat：WEB-INF\browsers 进运行时排除清单（裁定1：不覆盖/不删除）
		check("PublishDev.bat 排除 WEB-INF\\browsers",
				publishDev.contains("%SRC%\\WEB-INF\\browsers"));

		//5) build_release.py：按平台分发 + mode/噪音防线；.gitignore 排除运行时产物
		check("build_release 定义 Chromium 分发位置", buildRelease.contains("CHROMIUM_REL = \"tomcat/webapps/DocSystem/WEB-INF/browsers\""));
		check("build_release 支持按平台输入目录", buildRelease.contains("--chromium-dir") && buildRelease.contains("CHROMIUM_SEARCH_DIRS"));
		check("六个平台都声明了 Chromium 平台键", countOf(buildRelease, "chromium=\"") == 6);
		check("chrome-headless-shell 显式 755", buildRelease.contains("CHROMIUM_EXEC_BASENAMES"));
		check("__dirlock 等运行期文件不入包", buildRelease.contains("CHROMIUM_NOISE"));
		check("自检含 Chromium 防线", buildRelease.contains("Chromium 分发检查"));
		check("在线升级包也剔除 WEB-INF/browsers", buildRelease.contains("升级包剔除 WEB-INF/browsers"));
		check("第一阶段（convert_war）就删除 WEB-INF/browsers", countOf(buildRelease, "drop_war_browsers(") >= 2);
		check("上传安装端点存在且走超管校验",
				bussinessController.contains("@RequestMapping(\"/uploadInstallChromium.do\")")
						&& sliceMethod(bussinessController, "@RequestMapping(\"/uploadInstallChromium.do\")").contains("superAdminAccessCheck("));
		check("上传走分块续传通道（usage=InstallChromium → chromium-upload/）",
				bussinessController.contains("constants.DocUpload.InstallChromium") && mainJs.contains("usage: 4"));
		check("安装结果落盘跨重启（lastError 可供技术支持）", bussinessController.contains("chromiumInstallState.json")
				&& mainJs.contains("最近一次安装失败"));
		check("运行时支持 zip 手动安装（版本校验+暂存入位）",
				browserRuntime.contains("installChromiumBundledFromZip") && browserRuntime.contains("压缩包缺少当前版本对应的 chromium_headless_shell-"));
		check("上传 zip 顶层 browsers/ 目录条目被容忍（空 relative 仅放行目录）",
				browserRuntime.contains("if (entry.isDirectory()) continue;"));
		check("第一阶段（convert_war）也删除开发材料（docs/devDocs/test）", countOf(buildRelease, "drop_dev_material(") >= 2);
		String officialWarScript = new File("WebRoot/web/sales/docsysReleaseScripts/build_official_war.py").isFile()
				? read("WebRoot/web/sales/docsysReleaseScripts/build_official_war.py") : "";
		check("官网升级 war 生成脚本存在且复用第一阶段逻辑",
				!officialWarScript.isEmpty() && officialWarScript.contains("br.drop_war_browsers(")
						&& officialWarScript.contains("br.drop_dev_material(")
						&& officialWarScript.contains("br.ensure_office_fonts("));
		check(".gitignore 排除 WebRoot/WEB-INF/browsers", gitignore.contains("/WebRoot/WEB-INF/browsers"));

		//6) 前端管理台入口（zh/en）+ 状态/安装/轮询逻辑
		check("管理台侧边栏入口（zh/en）",
				sidebar.contains("data-eb-params=\"systemChromium\"") && sidebarEn.contains("data-eb-params=\"systemChromium\""));
		check("管理台页面模板存在",
				new File("WebRoot/manager/tmpl/systemChromium.html").isFile()
						&& new File("WebRoot/manager/tmpl/systemChromium_en.html").isFile());
		check("main.js 有状态/安装/轮询逻辑",
				mainJs.contains("/Bussiness/getChromiumStatus.do") && mainJs.contains("/Bussiness/installChromium.do")
						&& mainJs.contains("setTimeout(refreshChromiumStatus, 5000)"));

		System.out.println("=== 通过 " + passed + " 项，失败 " + failed + " 项 ===");
		if(failed > 0)
		{
			System.exit(1);
		}
	}

	private static int countOf(String content, String keyword)
	{
		int count = 0;
		int index = content.indexOf(keyword);
		while(index >= 0)
		{
			count++;
			index = content.indexOf(keyword, index + keyword.length());
		}
		return count;
	}

	/** 取从 marker 起到下一个方法声明（tab 或 4 空格缩进的 javadoc，或文件末尾）的内容，
	 * 粗略但足够做同方法内断言。BrowserRuntime 是 4 空格缩进、BussinessController 是 tab，
	 * 两种边界都认，取更近者——否则切片越过方法尾会把相邻方法的符号误算进来。 */
	private static String sliceMethod(String content, String marker)
	{
		int start = content.indexOf(marker);
		if(start < 0)
		{
			return "";
		}
		int from = start + marker.length();
		int endTab = content.indexOf("\n\t/**", from);
		int endSpace = content.indexOf("\n    /**", from);
		int end;
		if(endTab >= 0 && endSpace >= 0)
		{
			end = Math.min(endTab, endSpace);
		}
		else
		{
			end = Math.max(endTab, endSpace);
		}
		if(end < 0 || end - start > 9000)
		{
			end = Math.min(content.length(), start + 9000);
		}
		return content.substring(start, end);
	}

	private static void check(String name, boolean ok)
	{
		if(ok)
		{
			passed++;
			System.out.println("[PASS] " + name);
		}
		else
		{
			failed++;
			System.out.println("[FAIL] " + name);
		}
	}

	private static String read(String relativePath) throws Exception
	{
		File file = new File(relativePath);
		if(file.exists() == false)
		{
			throw new Exception("文件不存在: " + file.getAbsolutePath() + "（请把工作目录切到工程根 D:/Dev/DocSys 后运行）");
		}
		return new String(Files.readAllBytes(file.toPath()), Charset.forName("UTF-8"));
	}
}
