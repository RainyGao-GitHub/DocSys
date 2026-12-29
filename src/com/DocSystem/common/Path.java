package com.DocSystem.common;

import java.io.File;
import java.util.Date;

import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.WebApplicationContext;

import com.DocSystem.entity.Doc;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.User;

import util.ReadProperties;
import util.Encrypt.MD5;

public class Path {	
	public static String getDocSysWebParentPath(String localPath) {
		int pos = localPath.indexOf("/DocSystem");
		return localPath.substring(0, pos+1);
	}
	
	//path必须是标准格式
	public static int getLevelByParentPath(String path) 
	{
		//该函数不应该被频繁调用，如果出现频繁调用，那么应该是那里逻辑出错了，会引起系统性能问题
		//Log.debug("getLevelByParentPath() path:[" + path + "]");
		if(path == null || path.isEmpty())
		{
			//Log.debug("getLevelByParentPath() path:[" + path + "] level:" + 0);
			return 0;
		}
		
		String [] paths = path.split("/");
		int level = 0;
		for(int i=0; i < paths.length; i++)
		{
			if(paths[i].isEmpty())
			{
				continue;
			}
			
			level++;
		}
		Log.debug("getLevelByParentPath() path:[" + path + "] level:" + level);
		return level;
	}

	public static int seperatePathAndName(String entryPath, String [] result) {
		if(entryPath.isEmpty())
		{
			//It it rootDoc
			return -1;
		}
		
		String [] paths = entryPath.split("/");
		
		int deepth = paths.length;
		Log.debug("seperatePathAndName() deepth:" + deepth); 
		
		String  path = "";
		String name = "";
		
		//Get Name and pathEndPos
		int pathEndPos = 0;
		for(int i=deepth-1; i>=0; i--)
		{
			name = paths[i];
			if(name.isEmpty())
			{
				continue;
			}
			pathEndPos = i;
			break;
		}
		
		//Get Path
		int level = 0;
		for(int i=0; i<pathEndPos; i++)
		{
			String tempName = paths[i];
			if(tempName.isEmpty())
			{
				continue;
			}
			
			if(tempName.equals(".."))
			{
				Log.info("非法文件路径 [" + path + name + "]");
				return -2;
			}
			
			level++;
			path = path + tempName + "/";
		}
		
		result[0] = path;
		result[1] = name;

		return level;
	}
	
	public static int seperatePathAndNameWithoutCheck(String entryPath, String [] result) {
		if(entryPath.isEmpty())
		{
			//It it rootDoc
			return -1;
		}
		
		String [] paths = entryPath.split("/");
		
		int deepth = paths.length;
		Log.debug("seperatePathAndName() deepth:" + deepth); 
		
		String  path = "";
		String name = "";
		
		//Get Name and pathEndPos
		int pathEndPos = 0;
		for(int i=deepth-1; i>=0; i--)
		{
			name = paths[i];
			if(name.isEmpty())
			{
				continue;
			}
			pathEndPos = i;
			break;
		}
		
		//Get Path
		int level = 0;
		for(int i=0; i<pathEndPos; i++)
		{
			String tempName = paths[i];
			if(tempName.isEmpty())
			{
				continue;
			}			
			level++;
			path = path + tempName + "/";
		}
		
		result[0] = path;
		result[1] = name;

		return level;
	}
	
	//正确格式化仓库根路径
	public static String dirPathFormat(String path) {
		//如果传入的Path没有带/,给他加一个
		if(path == null || path.isEmpty())
		{
			return path;
		}
		
		String endChar = path.substring(path.length()-1, path.length());
		if(!endChar.equals("/"))	
		{
			path = path + "/";
		}
		return path;
	}

	//格式化本地路径
	public static String localDirPathFormat(String path, Integer OSType) {
		if(path == null || path.isEmpty())
		{
			path = "/";
		}
		else
		{
			path = path.replace('\\','/');
		}
		
		String [] paths = path.split("/");
		
		char startChar = path.charAt(0);
		if(startChar == '/')	
		{
			if(OS.isWinOS(OSType))
			{
				path = "C:/" + buildPath(paths);
			}
			else
			{
				path = "/" + buildPath(paths);
			}
		}
		else
		{
			if(OS.isWinOS(OSType))
			{
				if(OS.isWinDiskStr(paths[0]))
				{
					paths[0] = paths[0].toUpperCase();
					path = buildPath(paths);					
				}
				else
				{
					path = "C:/" + buildPath(paths);
				}
			}
			else
			{
				if(OS.isWinDiskStr(paths[0]))
				{
					paths[0] = "";	//去掉盘符信息
				}
				path = "/" + buildPath(paths);
			}
		}	

		return path;
	}

	private static String buildPath(String[] paths) {
		String path = "";
		for(int i=0; i<paths.length; i++)
		{
			String subPath = paths[i];
			if(!subPath.isEmpty())
			{
				path = path + subPath + "/";
			}
		}
		return path;
	}
	
	//系统日志所在的目录
	public static String getSystemLogParentPath(String docSysWebPath) {
		if(docSysWebPath == null || docSysWebPath.isEmpty())
		{
			return null;
		}
		int pos = docSysWebPath.indexOf("/tomcat");
		if(pos <= 0)
		{
			//return docSysWebPath + "../../../logs/";	//默认放在/docsys/logs目录
			return null;
		}
		
		return docSysWebPath.substring(0, pos) + "/logs/";
	}
	
	
	public static String getReposTmpPathForDoc(Repos repos, Doc doc) {
		String tmpDir = repos.getPath() + repos.getId() +  "/tmp/doc/" +  doc.getDocId() + "_" + doc.getName() + "/";
		FileUtil.createDir(tmpDir);
		return tmpDir;
	}
	
	public static String getReposTmpPathForPreview(Repos repos, Doc doc) {
		String docLocalPath = doc.getLocalRootPath() + doc.getPath() + doc.getName();
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/preview/" +  docLocalPath.hashCode() + "_" + doc.getName() + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForImagePreview(Repos repos, String path, String name) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/imgPreview/" +  path.hashCode() + "_" + name + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForVideoPreview(Repos repos, String path, String name) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/videoPreview/" +  path.hashCode() + "_" + name + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForPrint(Repos repos, String path, String name) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/print/" +  path.hashCode() + "_" + name + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForTextEdit(Repos repos, User login_user, boolean isRealDoc) {
		if(isRealDoc)
		{
			String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/TextEdit/" + login_user.getId() + "/RDOC/";
			FileUtil.createDir(userTmpDir);
			return userTmpDir;
		}

		//VDoc
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/TextEdit/" + login_user.getId() + "/VDOC/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForDownload(Repos repos, User login_user) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/download/" + login_user.getId() + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	public static String getReposTmpPathForDownload(Repos repos) {
		long curTime = new Date().getTime();
		String tmpDir = repos.getPath() + repos.getId() +  "/tmp/download/" + curTime + "/";
		FileUtil.createDir(tmpDir);
		return tmpDir;
	}
	
	public static String getReposTmpPathForUpload(Repos repos, User login_user) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/upload/" + login_user.getId() + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}

	//获取个人版本地文件编辑的映射信息文件路径（meta.json，记录缓存文件与原路径的映射及同步状态）
	public static String getLocalFileEditMetaPath(Repos repos, String key) {
		return repos.getPath() + repos.getId() + "/data/LocalFileEdit/" + key + "/";
	}

	//加解密临时目录，用完删除
	public static String getReposTmpPathForDecrypt(Repos repos) {
		long curTime = new Date().getTime();
		String tmpDir = repos.getPath() + repos.getId() +  "/tmp/encrypt/" + curTime + "/";
		FileUtil.createDir(tmpDir);
		return tmpDir;
	}
	
	//加解密临时目录，用完不删除
	public static String getReposTmpPathForZipDecrypt(Repos repos, Doc doc) {
		String tmpDir = repos.getPath() + repos.getId() +  "/tmp/zipDecrypt/" + doc.getDocId() + "_" + doc.getName() + "/";
		FileUtil.createDir(tmpDir);
		return tmpDir;
	}
	
	//根据路径来获取上层路径 
	protected static String getParentPath(String path) {
		if(path == null || path.length() < 2)
		{
			Log.debug("getParentPath() failed to get parentPath for path:" + path);
			return null;
		}
		
		//反向查找 "/"
		int pos = path.lastIndexOf("/", path.length() - 2);
		if(pos == -1)
		{
			Log.debug("getParentPath() failed to get parentPath for path:" + path);
			return null;
		}
		String parentPath = path.substring(0, pos+1);
        Log.debug("getParentPath() parentPath:" + parentPath);
		return parentPath;
	}
	
	public static String getParentPath(String path, int n, Integer OSType) {
		path = localDirPathFormat(path, OSType); //首先对路径进行统一格式化
		
		for(int i=0; i<n; i++)
		{
			path = getParentPath(path);
		}
		
		return path;
	}
	
	//WebPath was 
	public static String getWebPath(Integer OSType) {
		String webPath = null;
		try {
	        WebApplicationContext wac = ContextLoader.getCurrentWebApplicationContext();
	        webPath =  wac.getServletContext().getRealPath("/");
		} 
		catch (Exception e)
		{
			Log.info("getWebPath() 异常，系统出现严重错误,请检查系统!!");
			Log.info(e);
		}
        webPath = localDirPathFormat(webPath, OSType);
        Log.debug("getWebPath() webPath:" + webPath);
		return webPath;
	}
	
	//获取本地仓库默认存储位置（相对于仓库的存储路径）
	public static String getDefaultLocalVerReposPath(String path) {
		String localSvnPath = path + "DocSysVerReposes/";
		return localSvnPath;
	}
	
	protected String getDocPath(Doc doc) 
	{
		String path = doc.getPath();
		if(path == null)
		{
			return doc.getName();
		}

		return path + doc.getName();
	}
	
	//获取默认的仓库根路径
	public static String getDefaultReposRootPath(Integer OSType) {
		String path = ReadProperties.read("docSysConfig.properties", "defaultReposStorePath");
		if(path != null && !path.isEmpty())
		{
			return localDirPathFormat(path, OSType);
		}
		String dataRoot = getMxsDocDataRoot(OSType);
		if(dataRoot != null)
		{
			return dataRoot + DataRootService.DIR_REPOS + "/";
		}
		if(OS.isWinOS(OSType))
		{
			path = "C:/DocSysReposes/";
	    }	
		else
		{
			path = "/DocSysReposes/";
		}	    
		return path;
	}

	private static String getMxsDocDataRoot(Integer OSType) {
		String path = ReadProperties.read("docSysConfig.properties", DataRootService.KEY_DATA_ROOT);
		if(path == null || path.isEmpty())
		{
			return null;
		}
		return localDirPathFormat(path, OSType);
	}
	
	//获取MxsDoc数据存储路径（Data目录用于存放userImg/IndexLib）
	public static String getDataStorePath(Integer OSType) {
    	String path = null;
    	path = ReadProperties.read("docSysConfig.properties", "DBStorePath");
        if(path != null && !path.isEmpty())
        {
        	return Path.localDirPathFormat(path, OSType);
        }
        String dataRoot = getMxsDocDataRoot(OSType);
        if(dataRoot != null)
        {
        	return dataRoot + DataRootService.DIR_DB + "/";
        }

        switch(OSType)
        {
        case OS.Windows:
        	path = "C:/DocSysDB/";
        	break;
        case OS.Linux: 
        	path = "/data/DocSysDB/";
        	break;
        case OS.MacOS:
        	path = "/data/DocSysDB/";
        	break;
        }
        return path;
    }

	//获取Agent技能存储路径（存放外部/默认/进化技能的skills目录）
	//未配置时默认落在"仓库默认存储位置"下的 skills/ (如 C:/DocSysReposes/skills/)
	public static String getAgentSkillStorePath(Integer OSType) {
		String path = ReadProperties.read("docSysConfig.properties", "AgentSkillStorePath");
		if(path != null && !path.isEmpty())
		{
			return Path.localDirPathFormat(path, OSType);
		}
		//未配置：回退到仓库默认存储位置下的 skills/
		return getDefaultReposRootPath(OSType) + "skills/";
	}

	public static String getSaleDataStorePath(Integer OSType) {
    	String path = null;
    	path = ReadProperties.read("docSysConfig.properties", "SalesDataStorePath");
        if(path != null && !path.isEmpty())
        {
        	return Path.localDirPathFormat(path, OSType);
        }
        String dataRoot = getMxsDocDataRoot(OSType);
        if(dataRoot != null)
        {
        	return dataRoot + DataRootService.DIR_SALES + "/";
        }

        switch(OSType)
        {
        case OS.Windows:
        	path = "C:/DocSysSales/";
        	break;
        case OS.Linux: 
        	path = "/data/DocSysSales/";
        	break;
        case OS.MacOS:
        	path = "/data/DocSysSales/";
        	break;
        }
        return path;
    }	
	
	public static String getSystemLogStorePath(Integer OSType) {
    	String path = null;
    	path = ReadProperties.read("docSysConfig.properties", "SystemLogStorePath");
        if(path != null && !path.isEmpty())
        {
        	return Path.localDirPathFormat(path, OSType);
        }
        String dataRoot = getMxsDocDataRoot(OSType);
        if(dataRoot != null)
        {
        	return dataRoot + DataRootService.DIR_LOG + "/" + DataRootService.DIR_LOG_SUB + "/";
        }

        switch(OSType)
        {
        case OS.Windows:
        	path = "C:/DocSysLog/SystemLog/";
        	break;
        case OS.Linux: 
        	path = "/data/DocSysLog/SystemLog/";
        	break;
        case OS.MacOS:
        	path = "/data/DocSysLog/SystemLog/";
        	break;
        }
        return path;
    }	
	
	public static String getReposPath(Repos repos) {
		String path = repos.getPath();
		return path + repos.getId() + "/";
	}

	public static String getReposIndexLibPath(Repos repos) {
		String path = repos.getPath();
		return path + "IndexLib/" + repos.getId() + "/";
	}
	
	//获取仓库的实文件的本地存储根路径
	public static String getReposRealPath(Repos repos)
	{
		String reposRPath =  repos.getRealDocPath();
		if(reposRPath == null || reposRPath.isEmpty())
		{
			reposRPath = getReposPath(repos) + "data/rdata/";	//实文件系统的存储数据放在data目录下 
		}
		//Log.debug("getReposRealPath() " + reposRPath);
		return reposRPath;
	}
	
	//获取仓库的虚拟文件的本地存储根路径
	public static String getReposVirtualPath(Repos repos)
	{
		String reposVPath = getReposPath(repos) + "data/vdata/";	//实文件系统的存储数据放在data目录下 
		//Log.debug("getReposVirtualPath() " + reposVPath);
		return reposVPath;
	}
	
	//获取仓库的密码文件的存储路径
	public static String getReposPwdPath(Repos repos)
	{
		String reposPwdPath = getReposPath(repos) + "data/pwd/";	//实文件系统的存储数据放在data目录下 
		//Log.debug("getReposPwdPath() " + reposPwdPath);
		return reposPwdPath;
	}
	
	//仓库文件缓存根目录
	public static String getReposTmpPath(Repos repos) {
		String tmpDir = repos.getPath() + repos.getId() +  "/tmp/";
		return tmpDir;
	}
	
	
	//历史文件缓存目录，需要区分RDoc和VDoc
	public static String getReposTmpPathForHistory(Repos repos, String commitId, boolean isRealDoc) {
		if(isRealDoc)
		{	
			String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/History/rdata/" + commitId + "/";
			FileUtil.createDir(userTmpDir);
			return userTmpDir;
		}
		
		//is VDoc
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/History/vdata/" + commitId + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	//压缩文件解压缓存目录
	public static String getReposTmpPathForUnzip(Repos repos, User login_user) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/Unzip/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	//用户的仓库临时目录
	public static String getReposTmpPathForUser(Repos repos, User login_user) {
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/User/" + login_user.getId() + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}

	public static String getReposTmpPathForOfficeText(Repos repos, Doc doc) {
		String docLocalPath = doc.getLocalRootPath() + doc.getPath() + doc.getName();
		String userTmpDir = repos.getPath() + repos.getId() +  "/tmp/OfficeText/" + docLocalPath.hashCode() + "_" + doc.getName() + "/";
		FileUtil.createDir(userTmpDir);
		return userTmpDir;
	}
	
	
	//获取OfficeEditorApi的配置
	public static String getOfficeEditorApi() {
		String officeEditorApi = ReadProperties.read("docSysConfig.properties", "officeEditorApi");
		if(officeEditorApi != null && !officeEditorApi.isEmpty())
		{
			return officeEditorApi.replace("\\", "/");
		}
		return officeEditorApi;
	}
	
	//获取是否使用OnlyOffice转换引擎的配置（默认false=使用内置Java FileConverter）
	public static boolean getIsOnlyOfficeUsed() {
		String val = ReadProperties.read("docSysConfig.properties", "isOnlyOfficeUsed");
		if(val == null || val.isEmpty())
		{
			return false; // 默认使用FileConverter
		}
		return "1".equals(val) || "true".equalsIgnoreCase(val);
	}
	
	//获取「字体库缺失时自动生成」的配置（默认true=开启；见 devDocs/Office字体库自动生成方案.md）
	public static boolean getOfficeAutoGenerateFonts() {
		String val = ReadProperties.read("docSysConfig.properties", "OfficeAutoGenerateFonts");
		if(val == null || val.isEmpty())
		{
			return true; // 默认开启：新装/升级后字体库缺失时自动生成一次
		}
		return !("0".equals(val) || "false".equalsIgnoreCase(val));
	}
	
	//获取「字体库自动生成最大尝试次数」的配置（默认1=只自动尝试一次，失败后改为提示管理员手动重置）
	public static int getOfficeAutoGenerateFontsMaxAttempts() {
		String val = ReadProperties.read("docSysConfig.properties", "OfficeAutoGenerateFontsMaxAttempts");
		if(val != null && !val.isEmpty())
		{
			try {
				int attempts = Integer.parseInt(val.trim());
				if(attempts > 0)
				{
					return attempts;
				}
			} catch (Exception e) {
				Log.debug("getOfficeAutoGenerateFontsMaxAttempts() 配置值非法:" + val);
			}
		}
		return 1;
	}

	//获取「Office字体库是否并入本机系统字体」的配置（默认false=关闭：字体全集=core-fonts，core-fonts已预置全部Windows标准字体；见 devDocs/Office字体库预生成方案.md）
	public static boolean getOfficeUseSystemFonts() {
		String val = ReadProperties.read("docSysConfig.properties", "OfficeUseSystemFonts");
		if(val == null || val.isEmpty())
		{
			return false; //默认关闭：保证预生成字体库与目标机重生成结果一致
		}
		return "1".equals(val) || "true".equalsIgnoreCase(val);
	}
	
	public static Integer getLogLevel() {
		String logLevelString = ReadProperties.read("docSysConfig.properties", "logLevel");
		if(logLevelString != null && !logLevelString.isEmpty())
		{
			return Integer.parseInt(logLevelString);
		}
		return null;
	}
	
	//系统日志的名字，可以是目录或文件
	public static String getSystemLogFileName() {
		String name = "";
		
		name = ReadProperties.read("docSysConfig.properties", "SystemLogFileName");
	    if(name == null || "".equals(name))
	    {
			name = "catalina.log";
	    }	    
		return name;
	}
	
	public static String getVDocName(Doc doc) 
	{
		return doc.getDocId() + "_" + doc.getName();
	}
	
	protected static String getHashId(String path) 
	{
		String hashId = MD5.md5(path);
		Log.debug("getHashId() " + hashId + " for " + path);
		return hashId;
	}

	public static String getOfficeTextFileName(Doc doc) {
		File file = new File(doc.getLocalRootPath() + doc.getPath() + doc.getName());
		return "officeText_" + file.length() + "_" + file.lastModified() + ".txt";
	}
	
	public static String getPreviewFileName(Doc doc) {
		File file = new File(doc.getLocalRootPath() + doc.getPath() + doc.getName());
		return "preview_" + file.length() + "_" + file.lastModified() + ".pdf";
	}
	
	public static String getLocalVerReposURI(Repos repos, boolean isRealDoc) {
		String localVerReposURI = null;

		Integer verCtrl = null;
		String localSvnPath = null;

		if(isRealDoc)
		{
			verCtrl = repos.getVerCtrl();
			localSvnPath = repos.getLocalSvnPath();
		}
		else
		{
			verCtrl = repos.getVerCtrl1();
			localSvnPath = repos.getLocalSvnPath1();
		}	

		String reposName = getVerReposName(repos,isRealDoc);
		
		if(verCtrl == 1)
		{
			localVerReposURI = "file:///" + localSvnPath + reposName;
		}
		else
		{
			localVerReposURI = null;
			
		}
		return localVerReposURI;
	}
	
	public static String getLocalVerReposPath(Repos repos, boolean isRealDoc) {
		String localVerReposPath = null;
		
		String localSvnPath = null;
		if(isRealDoc)
		{
			localSvnPath = repos.getLocalSvnPath();
		}
		else
		{
			localSvnPath = repos.getLocalSvnPath1();
		}	

		if(localSvnPath == null || localSvnPath.isEmpty())
		{
			localSvnPath = repos.getPath() + "DocSysVerReposes/";
		}
		
		localSvnPath = dirPathFormat(localSvnPath);
		String reposName = getVerReposName(repos,isRealDoc);
		
		localVerReposPath = localSvnPath + reposName + "/";
		return localVerReposPath;
	}

	public static String getVerReposName(Repos repos,boolean isRealDoc) {
		String reposName = null;
		if(isRealDoc)
		{
			reposName = getVerReposName(repos.getId(), repos.getVerCtrl(), repos.getIsRemote(), isRealDoc);
		}
		else
		{
			reposName = getVerReposName(repos.getId(), repos.getVerCtrl1(), repos.getIsRemote(), isRealDoc);
		}
		return reposName;
	}
	
	public static String getVerReposName(Integer reposId, Integer verCtrl, Integer isRemote, boolean isRealDoc) {
		String reposName = null;
		
		Integer id = reposId;
		if(isRealDoc)
		{
			if(verCtrl == 1)
			{
				reposName = id + "_SVN_RRepos";
			}
			else if(verCtrl == 2)
			{
				if(isRemote !=null && isRemote == 1)
				{
					reposName = id + "_GIT_RRepos_Remote";
				}
				else
				{

					reposName = id + "_GIT_RRepos";
				}
			}
			else if(verCtrl == 3)	//磁盘历史版本: 存储位置固定, 与IP无关
			{
				reposName = id + "_DISK_RRepos";
			}
		}
		else
		{
			if(verCtrl == 1)
			{
				reposName = id + "_SVN_VRepos";
			}
			else if(verCtrl == 2)
			{
				if(isRemote != null && isRemote == 1)
				{

					reposName = id + "_GIT_VRepos_Remote";
				}
				else
				{
					reposName = id + "_GIT_VRepos";
				}
			}
			else if(verCtrl == 3)	//磁盘历史版本: 存储位置固定, 与IP无关
			{
				reposName = id + "_DISK_VRepos";
			}
		}
		return reposName;
	}
	
	//Build DocId by DocName
	public static Long buildDocIdByName(Integer level, String parentPath, String docName) 
	{
		String docPath = parentPath + docName;
		if(docName.isEmpty())
		{
			if(parentPath.isEmpty())
			{
				return 0L;
			}
			
			docPath = parentPath.substring(0, parentPath.length()-1);	//remove the last char '/'
		}
		
		Long docId = getDocId(level, docPath);	
		return docId;
	}
	
	public static Long getDocId(int level, String docPath)
	{
		return level*100000000000L + docPath.hashCode() + 102147483647L; //为了避免文件重复, 使用level*100000000 + docName的hashCode
	}
	
	protected Long buildPidByPath(int level, String path) 
	{
		if(path == null || path.isEmpty())
		{
			return 0L;
		}
		
		char lastChar = path.charAt(path.length()-1);
		if(lastChar == '/')
		{
			path = path.substring(0,path.length()-1);
		}
		
		Long pid = buildDocIdByName(level-1, path, "");
		return pid;
	}
	
	public static String getReposClusterDeployConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/clusterDeployConfigSetting/";
		return path;
	}
	
	public static String getReposEncryptConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/encryptSetting/";
		return path;
	}
	
	public static String getReposEncryptConfigFileName() {
		return "encryptConfig.txt";
	}
	
	//仓库「允许操作隐藏文件和系统文件」配置
	public static String getReposHiddenFileConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/hiddenFileSetting/";
		return path;
	}
	
	public static String getReposHiddenFileConfigFileName() {
		return "hiddenFileConfig.txt";
	}
	
	public static String getReposVersionIgnoreConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/versionIgnoreSetting/";
		return path;
	}

	public static String getReposCreatorAdminConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/creatorAdminSetting/";
		return path;
	}

	public static String getReposVersionExtentionConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/versionExtentionSetting/";
		return path;
	}
		
	public static String getReposTextSearchConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/textSearchSetting/";
		return path;
	}
	
	public static String getReposRecycleBinConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/recycleBinSetting/";
		return path;
	}
	
	public static String getReposTextSearchConfigPathForRealDoc(Repos repos) {
		String path = getReposPath(repos) + "data/textSearchSetting/RealDoc/";
		return path;
	}

	public static String getReposTextSearchConfigPathForVirtualDoc(Repos repos) {
		String path = getReposPath(repos) + "data/textSearchSetting/VirtualDoc/";
		return path;
	}
	
	public static String getReposRemoteStorageConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/remoteStorageSetting/";
		return path;
	}

	public static String getReposRemoteServerConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/remoteServerSetting/";
		return path;
	}
	
	public static String getReposAutoSyncupConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/autoSyncupSetting/";
		return path;
	}
	
	public static String getReposAutoBackupConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/autoBackupSetting/";
		return path;
	}
	
	public static String getReposLocalBackupConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/autoBackupSetting/localBackup/";
		return path;
	}
	
	public static String getReposRemoteBackupConfigPath(Repos repos) {
		String path = getReposPath(repos) + "data/autoBackupSetting/remoteBackup/";
		return path;
	}
	
	public static String getOfficeEditRootPath(Doc doc) {
		String path = doc.getReposPath() + "data/OfficeEdit/" + doc.getDocId() + "/";
		return path;
	}

	public static String getAIOfficeEditRoundPath(Repos repos, String ownerKey) {
		String path = repos.getPath() + repos.getId() + "/tmp/AIOfficeEdit/office-round-versions/" + ownerKey + "/";
		return path;
	}

	public static String getOfficeEditTmpPath(String dockey, Doc doc) {
		String path = doc.getReposPath() + "tmp/OfficeEdit/" + doc.getDocId() + "/" + dockey + "/";
		return path;
	}
	
	public static String getOfficeEditPath(String dockey, Doc doc) {
		String path = doc.getReposPath() + "data/OfficeEdit/" + doc.getDocId() + "/" + dockey + "/";
		return path;
	}

	public static String getOrgChangesPath(String dockey, Doc doc) {
		String path = getOfficeEditPath(dockey, doc) + "orgChanges/";
		return path;
	}

	public static String getChangesPath(String dockey, Doc doc) {
		String path = getOfficeEditPath(dockey, doc) + "data/changes/";
		return path;
	}
	
	public static String getIndexLibPathForChanges(String dockey,  Doc doc) {
		String path = getOfficeEditPath(dockey, doc) + "changesIndex/";
		return path;
	}
	
	public String getLocalPathForSave(String dockey, Doc doc) {
		String path = getOfficeEditPath(dockey, doc) + "save/";
		return path;
	}

	public static String getRepsFolderUploadLogPath(Repos repos, long startTime) {
		String path = getReposPath(repos) + "tmp/FolderUpload/" + startTime + "/upload.log";
		return path;
	}

	public static String getRepsFolderUploadLocalChangesRootPath(Repos repos, long startTime) {
		// TODO Auto-generated method stub
		String path = getReposPath(repos) + "tmp/FolderUpload/" + startTime + "/localChangedEntry/";
		return path;
	}

	public static String getRecycleBinRootPath(Repos repos) {
		String path = getReposPath(repos) + "RecycleBin/";
		return path;
	}
}
