package com.DocSystem.common;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UnsupportedEncodingException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.DosFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.fileupload.FileUploadException;
import org.apache.commons.io.FileUtils;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tools.ant.Project;
import org.apache.tools.ant.taskdefs.Zip;
import org.apache.tools.ant.types.FileSet;
import org.springframework.web.multipart.MultipartFile;

import info.monitorenter.cpdetector.io.ASCIIDetector;
import info.monitorenter.cpdetector.io.CodepageDetectorProxy;
import info.monitorenter.cpdetector.io.JChardetFacade;
import info.monitorenter.cpdetector.io.ParsingDetector;
import info.monitorenter.cpdetector.io.UnicodeDetector;
import util.DateFormat;
import util.ReturnAjax;
import util.Encrypt.Base64File;
import util.FileUtil.CompressPic;

public class FileUtil {
	
	/******* 隐藏文件/系统文件判定 *******/
	//判断是否为隐藏文件或系统文件（仓库「允许操作隐藏文件和系统文件」开关的判定口径，列表过滤与操作拦截共用）
	//Windows: 条目带 HIDDEN 或 SYSTEM 属性（File.isHidden() 只认 HIDDEN，不够）；非Windows: 名字以 "." 开头
	//仅判断条目自身: NOFOLLOW 避免把符号链接/junction（如 C:/Documents and Settings）目标的属性当成链接自身的属性
	public static boolean isHiddenOrSystemFile(File file, Integer OSType)
	{
		if(file == null)
		{
			return false;
		}
		
		String name = file.getName();
		if(name != null && name.startsWith("."))
		{
			return true;	//"." 开头（.git、.gitignore、.env 等）
		}
		
		if(OS.isWinOS(OSType))
		{
			try {
				DosFileAttributes attrs = Files.readAttributes(file.toPath(), DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				if(attrs.isHidden() || attrs.isSystem())
				{
					return true;
				}
			} catch (Exception e) {
				//读取属性失败（不存在/权限不足/非Windows卷）时回落 isHidden()
			}
		}
		
		return file.isHidden();
	}
	
	//逐级判断 localRootPath 下 relativePath(各级目录) + name(末级条目) 的每一级是否为隐藏/系统文件
	//末级条目允许不存在（新建/重命名），此时只能命中 "." 前缀规则
	public static boolean containsHiddenOrSystemEntry(String localRootPath, String path, String name, Integer OSType)
	{
		String relativePath = (path == null) ? "" : path;
		if(name != null && name.isEmpty() == false)
		{
			relativePath = relativePath + name;
		}
		if(relativePath.isEmpty())
		{
			return false;
		}
		
		String entryPath = Path.dirPathFormat(localRootPath);
		String[] components = relativePath.split("/");
		for(int i=0; i<components.length; i++)
		{
			String component = components[i];
			if(component.isEmpty())
			{
				continue;
			}
			entryPath = entryPath + component;
			if(isHiddenOrSystemFile(new File(entryPath), OSType))
			{
				return true;
			}
			entryPath = entryPath + "/";
		}
		return false;
	}
	
	//convert string to buffer with charset
	public static byte[] getBytes(String content, String charset) {
		if(content == null)
		{
			return null;
		}

		byte[] buff = null;
		try {
			if(charset == null)
			{
				buff = content.getBytes();
			}
			else
			{
				buff = content.getBytes(charset);
			}			
		} catch (Exception e) {
			Log.debug(e);
		}		
		return buff;
	}
	
	public static String getString(byte [] buffer, String charset) {
		if(buffer == null)
		{
			return null;
		}
		
		String content = null;
		if(charset == null)
		{
			content = new String(buffer);
		}
		else
		{
			try {
				content = new String(buffer, charset);
			} catch (UnsupportedEncodingException e) {
				Log.debug(e);
			}
		}
		return content;		
	}
	
	
	//自动检测文件字符编辑
	public static boolean saveDocContentToFile(String content, String path, String name) {
		String filePath = path + name;
		String encode = getCharset(filePath);
		if(encode == null)
		{
			encode = "UTF-8";
		}
		return  saveDocContentToFile(content, path, name, encode);
	}
    
	//使用指定或系统默认字符编码
	public static boolean saveDocContentToFile(String content, String path, String name,  String encode)
	{	
		Log.debug("saveDocContentToFile() encode:" + encode);
		if(content == null)
		{
			Log.debug("saveDocContentToFile() content is null");
			return false;
		}
		
		File folder = new File(path);
		if(!folder.exists())
		{
			//Log.debug("saveDocContentToFile() path:" + path + " not exists!");
			if(folder.mkdirs() == false)
			{
				Log.debug("saveDocContentToFile() mkdir path:" + path + " Failed!");
				return false;
			}
		}
			
		Log.debug("saveDocContentToFile " + path + name + " encode:" + encode);
		byte[] buff = getBytes(content, encode);
		return saveDataToFile(buff, path, name);		
	}
	
	public static boolean saveDataToFile(byte[] buff, String path, String name)
	{	
		if(buff == null)
		{
			Log.debug("saveDataToFile() buff is null");
			return false;
		}
		
		File folder = new File(path);
		if(!folder.exists())
		{
			if(folder.mkdirs() == false)
			{
				Log.debug("saveDataToFile() mkdir path:" + path + " Failed!");
				return false;
			}
		}
		
		boolean ret = false;
		String filePath = path + name;
		FileOutputStream out = null;
		try {
			out = new FileOutputStream(filePath);
			out.write(buff, 0, buff.length);
			ret = true;
		} catch (Exception e) {
			Log.debug("saveDataToFile() new FileOutputStream failed");
			Log.debug(e);
		} finally {
			if(out != null)
			{
				try {
					out.close();
				} catch (IOException e) {
					Log.debug(e);
				}
			}
		}
		return ret;
	}
	
	public static boolean saveDataToFile(byte[] buff, String filePath)
	{	
		if(buff == null)
		{
			Log.debug("saveDataToFile() buff is null");
			return false;
		}
		
		boolean ret = false;
		FileOutputStream out = null;
		try {
			out = new FileOutputStream(filePath);
			out.write(buff, 0, buff.length);
			ret = true;
		} catch (Exception e) {
			Log.debug("saveDataToFile() new FileOutputStream failed");
			Log.debug(e);
		} finally {
			if(out != null)
			{
				try {
					out.close();
				} catch (IOException e) {
					Log.debug(e);
				}
			}
		}
		return ret;
	}
	
	public static boolean saveDataToFile(byte[] buff, String path, String name, long offset, int size) {
		if(buff == null)
		{
			Log.debug("saveDataToFile() buff is null");
			return false;
		}

		boolean ret = false;
		RandomAccessFile in = null;
		String filePath = path + name;
		byte[] buffer = null;
		try 
		{			
			File file = new File(filePath);
			if(!file.exists() || !file.isFile())
			{
				Log.debug("saveDataToFile() " +filePath+ " 不存在或不是文件");
				return false;
			}

			long fileSize = file.length();
			//Log.debug("saveDataToFile() fileSize:[" + fileSize + "]");
			
			if(offset >= fileSize)
			{
				return false;
			}
			
			//Log.debug("saveDataToFile() size:[" + size + "]");
			if(offset + size > fileSize)
			{
				size = (int) (fileSize - offset);
			}
			//Log.debug("saveDataToFile() size:[" + size + "]");
			if(size  <= 0)
			{
				return false;
			}
			
			in = new RandomAccessFile(filePath, "rw");
			buffer = new byte[size];
			System.arraycopy(buff, 0, buffer, 0, size);
			in.seek(offset);
			in.write(buffer);	
			ret = true;
		} catch (Exception e) {
			Log.debug(e);
		} finally {
			if(in != null)
			{
				try {
					in.close();
				} catch (IOException e) {
					Log.debug(e);
				}	
			}
		}
		return ret;
	}
	
	public static String readDocContentFromFile(String path, String name) 
	{	
		String filePath = path + name;
		String encode = getCharset(filePath);
		return  readDocContentFromFile(path, name, encode);
	}
	
	public static String readDocContentFromFile2(String filePath) 
	{	
		if(FileUtil.isFileExist(filePath))
		{
			String encode = getCharset(filePath);
			byte[] buffer = readBufferFromFile(filePath);
			return getString(buffer, encode);
		}
		return "";
	}
	
	public static byte[] readBufferFromFile(String path, String name) 
	{
		return readBufferFromFile(path + name);
	}
	
	public static byte[] readBufferFromFile(String filePath) 
	{	
		try 
		{			
			File file = new File(filePath);
			if(!file.exists() || !file.isFile())
			{
				//Log.debug("readDocContentFromFile " +filePath+ " 不存在或不是文件");
				return null;
			}
			
			int fileSize = (int) file.length();
			//Log.debug("fileSize:[" + fileSize + "]");
			if(fileSize  <= 0)
			{
				return null;
			}
			
			byte buffer[] = new byte[fileSize];
			FileInputStream in;
			in = new FileInputStream(filePath);
			in.read(buffer, 0, fileSize);
			in.close();	
			return buffer;
		} catch (Exception e) {
			Log.debug(e);
			return null;
		}
	}
	
	public static byte[] readBufferFromFile(String path, String name, Long offset, int size) 
	{	
		byte buffer[] = null;
		RandomAccessFile in = null;
		String filePath = path + name;
		try 
		{			
			File file = new File(filePath);
			if(!file.exists() || !file.isFile())
			{
				Log.debug("readDocContentFromFile " +filePath+ " 不存在或不是文件");
				return null;
			}

			long fileSize = file.length();
			//Log.debug("readBufferFromFile fileSize:[" + fileSize + "]");
			
			if(offset >= fileSize)
			{
				return null;
			}
			
			//Log.debug("readBufferFromFile size:[" + size + "]");
			if(offset + size > fileSize)
			{
				size = (int) (fileSize - offset);
			}
			//Log.debug("readBufferFromFile size:[" + size + "]");
			if(size  <= 0)
			{
				return null;
			}
			
			in = new RandomAccessFile(filePath, "r");
			buffer = new byte[size];
			in.seek(offset);
			in.read(buffer);	
			return buffer;
		} catch (Exception e) {
			Log.debug(e);
		} finally {
			if(in != null)
			{
				try {
					in.close();
				} catch (IOException e) {
					Log.debug(e);
				}	
			}
		}
		return buffer;
	}
	
	public static String readDocContentFromFile(String path, String name, String encode) 
	{	
		byte buffer[] = readBufferFromFile(path, name);
		if(buffer == null)
		{
			return null;
		}
		
		return getString(buffer, encode);
	}
	
	public static String readDocContentFromFile(String path, String name, Long offset, int size) 
	{	
		String filePath = path + name;
		String encode = getCharset(filePath);
		return  readDocContentFromFile(path, name, encode, offset, size);
	}
	
	
	public static String readDocContentFromFile(String path, String name, String encode, Long offset, int size) 
	{	
		Log.debug("readDocContentFromFile() encode:" + encode);
		byte buffer[] = readBufferFromFile(path, name, offset, size);
		return getString(buffer, encode);			
	}
	
	public static boolean copyFile(String srcFilePath,String dstFilePath,boolean cover){
        File srcFile=new File(srcFilePath);
        if(srcFile.exists() == false)
        {
    		Log.info("copyFile() srcFilePath:" + srcFilePath + " not exists!");
    		return false;
        }

    	File dstFile=new File(dstFilePath);
    	if(dstFile.exists())
    	{		    	
	    	if(cover == false)
	    	{
	    		//不允许覆盖
	    		Log.info("copyFile() " + dstFilePath + " exists!");
	    		return false;
	    	}
	    	
	    	if(dstFile.isDirectory())
	    	{
	    		dstFile.delete();
	    	}
    	}
    	else
    	{
    		//检查parentFile是否存在，不存在则创建
    		File parentFile = dstFile.getParentFile();
    		if(parentFile.exists() == false)
    		{
    			if(parentFile.mkdirs() == false)
    			{
    				Log.info("copyFile() create parent folder:" + parentFile.getAbsolutePath() + " failed!");
    				return false;
    			}
    		}
    	}    	
    	
    	boolean ret = false;
        FileInputStream in=null;
        FileOutputStream out=null;
        FileChannel inputChannel = null;    
        FileChannel outputChannel = null;   
    
        try {
	        //Copy by Channel
	        in=new FileInputStream(srcFilePath);
	        out=new FileOutputStream(dstFilePath);
	        inputChannel = in.getChannel();    
	        outputChannel = out.getChannel();   
	        outputChannel.transferFrom(inputChannel, 0, inputChannel.size());
	        inputChannel.close();
		    outputChannel.close();
		    in.close();
		    out.close();
		    ret = true;
        }
    	catch (Exception e) { 
    		Log.error("copyFile() from " + srcFilePath + " to " + dstFilePath + " Exception"); 
    		Log.debug(e); 
    	} finally {
			try {
	    		if(inputChannel != null)
	    		{
	    			inputChannel.close();
	    		}
	    		if(outputChannel != null)
	    		{
					outputChannel.close();
	    		}
	    		if(in != null)
	    		{
	    			in.close();
	    		}
	    		if(out != null)
	    		{
	    			out.close();
	    		}
			} catch (Exception e) {
				Log.debug(e);
			}

    	}
    	return ret;
    }
    
    //strict: true there is not file and dir, false: there is no file
	public static boolean isEmptyDir(String dirPath, boolean strict) 
	{
		//Log.debug("isEmptyDir() dirPath:" + dirPath);
		File dir = new File(dirPath);
		if(isEmptyDir(dir, strict) == true)
		{
			//Log.debug("isEmptyDir() " + dirPath + " 本地是空目录");
			return true;
		}
		return false;
	}
	
    //strict: true there is not file and dir, false: there is no file
	public static boolean isEmptyDir(File dir, boolean strict) 
	{
    	if(!dir.exists())
    	{
    		return true;
    	}
    	    	
    	File[] fileList = dir.listFiles();
    	if(fileList != null && fileList.length > 0)
    	{
    		if(strict)
    		{
    			return false;
    		}
    		
    		for(int i=0; i< fileList.length; i++)
    		{
    			if(fileList[i].isFile())
    			{
    				return false;
    			}
    			
    			if(isEmptyDir(fileList[i], strict) == false)
    			{
    				return false;
    			}
    		}
    	}    	
		return true;
	}

    public static boolean copyDir(String srcPath, String dstPath, boolean cover) 
    {
	    try {
	    	//Check the srcDir
	    	File srcDir = new File(srcPath); 
	    	if(srcDir.exists() == false)
	    	{
    			Log.error("copyDir() srcPath not exists:"+srcPath);
    			return false;	    				    		
	    	}
	    	
	    	Log.info("copyDir() copy Dir:" + srcPath + " to " + dstPath + " cover:" + cover);
	    	
	    	//Check the newPath
	    	File dstDir = new File(dstPath);
	    	if(dstDir.exists())
	    	{
	    		if(cover == false)
	    		{
	    			Log.error("copyDir() dstPath exists:"+dstPath);
	    			return false;	    			
	    		}
	    	}
	    	else
	    	{
	    		if(dstDir.mkdirs() == false)
	    		{
	    			Log.error("copyDir() Failed to create dir:"+dstPath);
	    			return false;
	    		}
	    	}
	    	
		    String[] file=srcDir.list(); 
		    File temp=null; 
		    for (int i = 0; i < file.length; i++) 
		    { 
		    	String subSrcFilePath = null;
		    	String subDstFilePath = null;
		    	if(srcPath.endsWith(File.separator))
		    	{ 
		    		subSrcFilePath = srcPath+file[i];
		    		subDstFilePath = dstPath + file[i];
		    	} 
		    	else
		    	{ 
		    		subSrcFilePath = srcPath+File.separator+file[i];
		    		subDstFilePath = dstPath+File.separator+file[i];
		    	} 

	    		temp=new File(subSrcFilePath); 
		    	if(temp.isFile())
		    	{ 
		    		copyFile(subSrcFilePath, subDstFilePath, cover);
		    	}
		    	else //if(temp.isDirectory()) //如果是子文件夹
		    	{ 
		    		copyDir(subSrcFilePath, subDstFilePath, cover); 
		    	} 
		    } 
	    } 
	    catch (Exception e) 
	    { 
	    	Log.error("copyDir from " + srcPath  + " to " + dstPath + " 异常"); 
	    	Log.debug(e); 
	    	return false;
	    }
	    return true;
    }
    
    //Copy FileOrDir
    public static boolean copyFileOrDir(String srcPath, String dstPath,boolean cover){
	    //Check the newPath
	    File dstDir = new File(dstPath);
	    if(dstDir.exists())
	    {
	    	if(cover == false)
	    	{
	    		Log.debug("copyFileOrDir() dstPath exists:"+dstPath);
	    		return false;	    			
	    	}
	    }
	    
	    File srcDir = new File(srcPath);
	    if(srcDir.isFile())
	    {
	    	if(false == copyFile(srcPath, dstPath, cover))
	    	{
	    		Log.debug("copyFileOrDir() copyFile Failed:"+dstPath);
		    	return false;
	    	}
	    }
	    else
	    {
	    	if(false == copyDir(srcPath, dstPath, cover))
	    	{
	    		Log.debug("copyFileOrDir() copyDir Failed:"+dstPath);
		    	return false;
	    	}
	    }
	    return true;
	}
    
	public static boolean checkAddLocalDirectory(String localParentPath) {
		File parentDir = new File(localParentPath);
		if(parentDir.exists() == false)
		{
			return parentDir.mkdirs();
		}
		return true;		
	}
	
    //Create Directory
    public static boolean createDir(String path){
    	File dir=new File(path);
        if(dir.exists())
        {
        	return true;
        }

        boolean ret = false;
        try {
        	ret = dir.mkdirs();
        } catch(Exception e) {
        	Log.debug(e);
        }
    	return ret;
    }
    
    //Create File
    public static boolean createFile(String path,String filename){
        File dir = new File(path);
        if(!dir.exists())
        {
        	if(dir.mkdirs() == false)
        	{
        		return false;
        	}
        }
        
    	File file=new File(path+"/"+filename);
        if(!file.exists())
        {    
        	try {
				return file.createNewFile();
			} catch (IOException e) {
				Log.debug(e);
				return false;
			}
        }
        else
        {
        	return true;
        }
    }
    
    //Delete File
    public static boolean delFile(String path){
        File file=new File(path);
        if(file.exists())
        {
        	if(file.isFile())
        	{
        		return file.delete();	
        	}
        	else
        	{
        		return false;
        	}
        }
        return true;
    }
    
    protected long getFileOrDirSize(File file, boolean isFile) {
		if(isFile)
		{
			return file.length();
		}
		
		return getFolderSize(file);
	}

    protected long getFolderSize(File file) {
		return FileUtils.sizeOfDirectory(file);
	}
    

    
    //Delete Directory, path must be dir path
    public static boolean delDir(String path){
        File dir=new File(path);
        if(dir.exists())
        {
        	Log.info("delDir() delete Dir:" + path);
            File[] tmp=dir.listFiles();            
            for(int i=0;i<tmp.length;i++)
            {
            	String subDirPath = path+"/"+tmp[i].getName();
                if(tmp[i].isDirectory())
                {
                    if(delDir(subDirPath) == false)
                    {
                    	Log.debug("delDir() delete subDir Failed:" + subDirPath);
                    	return false;
                    }
                }
                else
                {
                    if(tmp[i].delete() == false)
                    {
                    	Log.debug("delDir() delete subFile Failed:" + subDirPath);
                    	return false;
                    }
                }
            }
            
            if(dir.delete() == false)
            {
            	Log.info("delDir() delete Dir Failed:" + path);
                return false;
            }
        }
        return true;
    }
	
    //Delete Directory or File
    public static boolean delFileOrDir(String path){
        File file=new File(path);
        if(file.exists())
        {
            if(file.isDirectory())
            {
            	Log.info("delFileOrDir() delete Dir:" + path);
	            File[] tmp=file.listFiles();            
	            for(int i=0;i<tmp.length;i++)
	            {
	            	String subDirPath = path+"/"+tmp[i].getName();
	                if(delFileOrDir(subDirPath) == false)
	                {
	                	Log.debug("delFileOrDir() delete subDir Failed:" + subDirPath);
	                    return false;
	                }
	            }
	            
	            if(file.delete() == false)
	            {
	            	Log.info("delFileOrDir() delete Dir Failed:" + path);
	                return false;
	            }
	            return true;	            
            }
            
            if(file.delete() == false)
            {
            	Log.debug("delFileOrDir() delete File Failed:" + path);
            	return false;
            }
            return true;
        }
        return true;
    }
    
    //Clear Directory
    public static boolean clearDir(String path){
        File file=new File(path);
        File[] tmp=file.listFiles();
        if(tmp != null)
        {
	        for(int i=0;i<tmp.length;i++)
	        {
	        	String subDirPath = path+"/"+tmp[i].getName();
	            if(delFileOrDir(subDirPath) == false)
	            {
	            	Log.debug("delFileOrDir() delete subDir Failed:" + subDirPath);
	                return false;
	            }
	        }
        }
        return true;
    }
    
    //检查文件是否存在
    public static boolean isFileExist(String path){
    	File file=new File(path);
        return file.exists();
    }
    
	public static boolean saveFileEx(MultipartFile srcFile,String path,String fileName)
	{					
		File forder1 = new File(path);
		if(!forder1.exists())
		{
			Log.debug("saveFile() path:" + path + " not exists!");
			forder1.mkdirs(); //创建目录
		}
		
		File dstFile = new File(path,fileName);
		
		boolean ret = true;
		try {
			srcFile.transferTo(dstFile);
		} catch (Exception e) {
			ret = false;
			Log.debug(e);
		}
		return ret;
	}
    
	public static String saveFile(MultipartFile srcFile,String path,String fileName)throws Exception{		
		if(fileName==null || "".equals(fileName))
		{
			Log.debug("saveFile() fileName is empty!");
			return null;
		}
		
		//底层接口不能主动创建上层目录，不存在上层目录则直接报错
		File forder1 = new File(path);
		if(!forder1.exists())
		{
			Log.debug("saveFile() path:" + path + " not exists!");
			forder1.mkdirs(); //创建目录
		}
		
		File dstFile = new File(path,fileName);
		
		srcFile.transferTo(dstFile);
		return fileName;
	}
	
    //Move FileOrDir
    public static boolean moveFileOrDir(String oldpath,String oldName,String newpath,String newName,boolean cover){
    	
    	String oldFilePath = oldpath + oldName;
    	String newFilePath = newpath + newName;
    	
    	return moveFileOrDir(oldFilePath, newFilePath, cover);    	
    }
    
    public static boolean moveFileOrDir(String oldFilePath, String newFilePath, boolean cover)
    {	
    	if(!oldFilePath.equals(newFilePath))
        {
            File oldfile=new File(oldFilePath);
            if(oldfile.exists() == false)
            {
            	Log.info("moveFileOrDir() oldFilePath:" + oldFilePath + " does not exist");
            	return false;
            }
            
            File newfile=new File(newFilePath);
            if(newfile.exists()) //若在待转移目录下，已经存在待转移文件
            {
            	Log.info("moveFileOrDir() newFilePath:" + newFilePath + " already exists");
            	if(cover)//覆盖
                {
                	Log.info("moveFileOrDir() 强制覆盖！");
                	newfile.delete();
                    return oldfile.renameTo(newfile);
                }
                else
                {
                    return false;
                }
            }
            else
            {
            	return oldfile.renameTo(newfile);
            }
        }
        else
        {
        	Log.info("moveFileOrDir() newFilePath:" + newFilePath + " is same to oldFilePath:" + oldFilePath);
        	return true;
        }
    }
	
	//向文件末尾追加内容
    public static boolean appendContentToFile(String filePath, String content, String encode) {
        try {
            // 打开一个随机访问文件流，按读写方式
            RandomAccessFile randomFile = new RandomAccessFile(filePath, "rw");
            // 文件长度，字节数
            long fileLength = randomFile.length();
            //将写文件指针移到文件尾。
            randomFile.seek(fileLength);
			
            byte[] buff;
			if(encode == null)
			{
				buff = content.getBytes();
			}
			else
			{
				buff = content.getBytes(encode); //将String转成指定charset的字节内容
			}
            randomFile.write(buff);
            
            randomFile.close();
            return true;
        }
        catch (Exception e) 
        {
            Log.debug(e);
        }
        return false;
    }
    
    public static String getFileSuffix(String filePath)
    {
    	int index = filePath.lastIndexOf(".");
    	if(index == -1)
    	{
    		return ""; //未知类型
    	}
    	String suffix = filePath.substring(index + 1);
    	//Log.debug("getFileSuffix() " + suffix);
    	return suffix.toLowerCase();
    }
    
    public static String getOrgFileSuffix(String filePath)
    {
    	int index = filePath.lastIndexOf(".");
    	if(index == -1)
    	{
    		return ""; //未知类型
    	}
    	String suffix = filePath.substring(index + 1);
    	return suffix;
    }

	public static String getFileNameWithoutSuffix(String filePath)
	{
		int index = filePath.lastIndexOf(".");
		if(index == -1)
		{
			return filePath;
		}
		return filePath.substring(0, index);
	}
    
	public static boolean isOfficeFile(String name) 
	{
		String fileSuffix = getFileSuffix(name);
		return isOffice(fileSuffix);
	}
	
	public static boolean isTextFile(String name) {
		String fileSuffix = getFileSuffix(name);
		return isText(fileSuffix);
	}
	
	protected boolean isTxzFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".txz") + 4;
		if(pos == name.length())
		{
			return true;
		}
		
		pos = name.toLowerCase().lastIndexOf(".tar.xz") + 7;
		return pos == name.length();
	}

	protected boolean isTgzFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".tgz") + 4;
		if(pos == name.length())
		{
			return true;
		}	
		
		pos = name.toLowerCase().lastIndexOf(".tar.gz") + 7;
		return pos == name.length();
	}

	protected boolean isTarBz2File(String name) {
		int pos = name.toLowerCase().lastIndexOf(".tbz2") + 5;
		if(pos == name.length())
		{
			return true;
		}
		
		pos = name.toLowerCase().lastIndexOf(".tar.bz2") + 8;
		return pos == name.length();
	}

	protected boolean isTarFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".tar") + 4;
		return pos == name.length();
	}
	
	protected boolean isBz2File(String name) {
		int pos = name.toLowerCase().lastIndexOf(".bz2") + 4;
		return pos == name.length();
	}
	
	protected boolean isXzFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".xz") + 3;
		return pos == name.length();
	}
	
	protected boolean isGzFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".gz") + 3;
		return pos == name.length();
	}

	protected boolean is7zFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".7z") + 3;
		return pos == name.length();
	}

	protected boolean isRarFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".rar") + 4;
		return pos == name.length();
	}
	
	protected boolean isZipFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".zip") + 4;
		return pos == name.length();
	}
	
	protected boolean isWarFile(String name) {
		int pos = name.toLowerCase().lastIndexOf(".war") + 4;
		return pos == name.length();
	}
	
	public static boolean isCompressFile(String name) {
		String fileSuffix = getFileSuffix(name);
		return isZip(fileSuffix);
	}
	
	public static String getCompressFileType(String name)
	{
		String fileSuffix = getFileSuffix(name);
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return null;
		}
		
		switch(fileSuffix)
		{
		case "zip":
		case "war":
		case "rar":
		case "7z":
		case "tar":
		case "tgz":
		case "txz":
		case "tbz2":
			return fileSuffix;
		case "gz":
			int pos = name.toLowerCase().lastIndexOf(".tgz") + 4;
			if(pos == name.length())
			{
				return "tgz";
			}	
			pos = name.toLowerCase().lastIndexOf(".tar.gz") + 7;
			if(pos == name.length())
			{
				return "tar.gz";
			}
			return fileSuffix;
		case "xz":
			int pos1 = name.toLowerCase().lastIndexOf(".txz") + 4;
			if(pos1 == name.length())
			{
				return "txz";
			}	
			pos1 = name.toLowerCase().lastIndexOf(".tar.xz") + 7;
			if(pos1 == name.length())
			{
				return "tar.xz";
			}
			return fileSuffix;
		case "bz2":
			int pos2 = name.toLowerCase().lastIndexOf(".tbz2") + 5;
			if(pos2 == name.length())
			{
				return "tgz";
			}	
			pos2 = name.toLowerCase().lastIndexOf(".tar.bz2") + 8;
			if(pos2 == name.length())
			{
				return "tar.bz2";
			}
			return fileSuffix;
		default:
			return null;
		}
	}
	
	public static boolean isZip(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}

		switch(fileSuffix)
		{
		case "zip":
		case "war":
		case "rar":
		case "7z":
		case "tar":
		case "tgz":
		case "gz":
		case "txz":
		case "xz":
		case "bz2":
		case "tbz2":
			return true;
		default:
			break;
		}
		return false;
	}
	
	protected static boolean isFontFile(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}

		switch(fileSuffix)
		{
		case "ttf":
		case "otf":
		case "woff":
		case "woff2":
		case "eot":
		case "svg":
		case "pfb":
		case "pfm":
		case "ps":
			return true;
		default:
			break;
		}
		return false;
	}
	
	public static boolean isOfficeFontFile(String name) 
	{
		String fileSuffix = getFileSuffix(name);
		return isFontFile(fileSuffix);
	}
	
	public static boolean isPdf(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}

		switch(fileSuffix)
		{
		case "pdf":
			return true;
		default:
			break;
		}
		return false;
	}

	public static boolean isText(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}

		switch(fileSuffix)
		{
		//text
		case "txt":
		//csv（逗号分隔的纯文本表格；此前只被 isOffice 认领却没有抽取分支 → get_doc 会误报"非文本"）
		case "csv":
		//markdown
		case "md":
		//code
		case "cpp":
		case "hpp":
		case "c":
		case "h":
		case "java":
		case "py":
		case "go":
		case "js":
		case "css":
		case "html":			
		case "jsp":
		case "php":
		//config
		case "json":
		case "xml":
		case "sql":
		case "properties":
		case "conf":
		case "cnf":
		case "asn":
		//script		
		case "sh":
		case "bash":
		case "bat":
		case "yaml":
		case "yml":
		case "cmake":
		//log
		case "log":	
		case "out": 	
		//email
		//case "msg":			
			return true;
		default:
			break;
		}
		return false;
	}
	public static boolean isPicture(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}
		
		switch(fileSuffix)
		{
		case "jpg":
		case "jpeg":
		case "png":
		case "gif":
		case "bmp":
		case "webp":
		case "mpg":
			return true;
		default:
			break;
		}
		return false;
	}
	
	public static boolean isVideo(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}
		
		switch(fileSuffix)
		{
		case "avi":
		case "mov":
		case "mpeg":
		case "mpg":
		case "mp4":
		case "rmvb":
		case "asf":
		case "flv":
		case "ogg":
			return true;
		default:
			break;
		}
		return false;
	}
	
	public static boolean isOffice(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}
		
		switch(fileSuffix)
		{
		case "doc":
		case "docx":
		case "xls":
		case "xlsx":
		case "ppt":
		case "pptx":
		case "csv":
		case "wps":
		case "et":
		case "dps":
			return true;
		default:
			break;
		}
		return false;
	}	
	
	public static boolean isCad(String fileSuffix) {
		if(fileSuffix == null)
		{
			//"未知文件类型"
			return false;
		}
		
		switch(fileSuffix)
		{
		case "dwg":
		case "dxf":
		case "stl":
			return true;
		default:
			break;
		}
		return false;
	}

	/***** compress with Zip *****/
    public static boolean compressWithZip(String srcPathName, String finalFile, String encoding) 
    {
    	File zipFile = new File(finalFile);	//finalFile
    	
        File srcdir = new File(srcPathName); //srcFile or Dir
        if (!srcdir.exists()){
        	Log.debug(srcPathName + "不存在！");
        	return false;
        }   
            
        Project prj = new Project();    
        Zip zip = new Zip();    

        //动态设置编码
        setEncodding(zip, encoding);

        zip.setProject(prj);    
        zip.setDestFile(zipFile);    
        FileSet fileSet = new FileSet();    
        fileSet.setProject(prj);    
        fileSet.setDir(srcdir);    
        //fileSet.setIncludes("**/*.java"); //包括哪些文件或文件夹 eg:zip.setIncludes("*.java");    
        //fileSet.setExcludes(...); //排除哪些文件或文件夹    
        zip.addFileset(fileSet);    
        zip.execute();  
		
        if(zipFile.exists())
        {
        	return true;
        }
        return false;
    }
    
	/***** compress with Zip *****/
    public static boolean compressMultiFolderWithZip(List<String> folderList, String finalFile, String encoding) 
    {
    	File zipFile = new File(finalFile);	//finalFile
    	
        Project prj = new Project();    
        Zip zip = new Zip();    

        //动态设置编码
        setEncodding(zip, encoding);
        
        zip.setProject(prj);    
        zip.setDestFile(zipFile);    
        
        for(int i=0; i < folderList.size(); i++)
        {
        	File srcdir = new File(folderList.get(i));
            if (srcdir.exists())
            {
            	FileSet fileSet = new FileSet();    
            	fileSet.setProject(prj);    
            	fileSet.setDir(srcdir);    
            	//fileSet.setIncludes("**/*.java"); //包括哪些文件或文件夹 eg:zip.setIncludes("*.java");    
            	//fileSet.setExcludes(...); //排除哪些文件或文件夹    
            	zip.addFileset(fileSet);
            }
            else
            {
            	Log.info("compressMultiFolderWithZip() " + folderList.get(i) + "不存在！");
            }
        }
        
        zip.execute();  
		
        if(zipFile.exists())
        {
        	return true;
        }
        return false;
    }
    
    public static void setEncodding(Zip zip, String encoding) 
    {
    	if(encoding == null)
    	{
	        // 动态选择编码
	        String systemEncoding = System.getProperty("sun.jnu.encoding", "UTF-8");
	        String fileEncoding = System.getProperty("file.encoding", "UTF-8");
	        // 优先使用系统文件编码
	        if ("GBK".equalsIgnoreCase(fileEncoding) || "GB2312".equalsIgnoreCase(fileEncoding)) 
	        {
	            zip.setEncoding("GBK");
	            zip.setComment("GBK");
	        }
	        else 
	        {
	            zip.setEncoding("UTF-8");
	            zip.setComment("UTF-8");
	        }
	        
	        Log.debug("使用编码：" + zip.getEncoding() + 
	                  ", 系统编码：" + systemEncoding + 
	                  ", 文件编码：" + fileEncoding);
    	}
    	else
    	{
    		//TODO: 使用用户指定的字符编码
	        Log.debug("使用编码：" + encoding ); 
            zip.setEncoding(encoding);
            zip.setComment(encoding);
    	}
    }

	/***** compress with 7Z *****/
    public static boolean compressWith7z(String inputFile, String outputFile) 
    {
    	boolean ret = false;
    	SevenZOutputFile out = null;
    	try {
	    	File input = new File(inputFile);
	        if (!input.exists()) 
	        {
	        	Log.debug(inputFile + " 不存在");
	        	return false;
	        }
	        
	        out = new SevenZOutputFile(new File(outputFile));
	        compress(out, input, null);
	        ret = true;
    	} catch(Exception e) {
    		Log.debug(e);
    	} finally {
    		if(out != null)
    		{
    			try {
					out.close();
				} catch (IOException e) {
					Log.debug(e);
				}
    		}
    	}
    	return ret;
    }
    
    //递归压缩
    public static void compress(SevenZOutputFile out, File input, String name) throws Exception 
    {
	    if (name == null) {
	    	name = input.getName();
	    }
        
	    SevenZArchiveEntry entry = null;
        //如果路径为目录（文件夹）
        if (input.isDirectory()) {
        	//取出文件夹中的文件（或子文件夹）
            File[] flist = input.listFiles();

            if (flist.length == 0)//如果文件夹为空，则只需在目的地.7z文件中写入一个目录进入
            {
            	entry = out.createArchiveEntry(input,name + "/");
                out.putArchiveEntry(entry);
            } 
            else//如果文件夹不为空，则递归调用compress，文件夹中的每一个文件（或文件夹）进行压缩
            {
            	for (int i = 0; i < flist.length; i++) {
            		compress(out, flist[i], name + "/" + flist[i].getName());
                }
            }
        } 
        else//如果不是目录（文件夹），即为文件，则先写入目录进入点，之后将文件写入7z文件中
        {
        	FileInputStream fos = new FileInputStream(input);
            BufferedInputStream bis = new BufferedInputStream(fos);
            entry = out.createArchiveEntry(input, name);
            out.putArchiveEntry(entry);
            int len = -1;
            //将源文件写入到7z文件中
            byte[] buf = new byte[1024];
            while ((len = bis.read(buf)) != -1) {
            	out.write(buf, 0, len);
            }
            bis.close();
            fos.close();
            out.closeArchiveEntry();
       }
    }
    
	/***************************图片上传相关接口*****************************/
	protected static String[] IMGALLOWDTYPES = {"JPG","JPEG","PNG","GIF","BMP"};
	
	/**
	 * 保存前台传回的图片
	 * @param imgFile
	 * @param path 保存地址
	 * @oaram compressPath 压缩图片地址
	 * @return 上传文件名称
	 */
	public String saveImg(MultipartFile imgFile,String path,String compressPath,boolean limitType)throws Exception{
		String imgName = imgFile.getOriginalFilename();
		String ext = imgName.substring(imgName.lastIndexOf('.')+1);
		ext = ext.toLowerCase();
		//可以上传的图片类型
		//定义一个数组，用于保存可上传的文件类型
		
		
		long fileSize = imgFile.getSize();
		if(fileSize==0){
			return null;
		}
		Log.debug("文件大小：" + Math.floor(fileSize/1024));
		if(limitType){
			if(fileSize>200*1024*1024){
				throw new FileUploadException("上传文件过大");
			}
			List<String> fileTypes = new ArrayList<String>();
			fileTypes.add("jpg");
			fileTypes.add("jpeg");
			fileTypes.add("bmp");
			fileTypes.add("gif");
			fileTypes.add("png");
			if(!fileTypes.contains(ext)){
				throw new Exception("上传文件格式不支持");
			}
		}else{
			if(fileSize>20*1024*1024){
				throw new FileUploadException("上传图片过大");
			}
		}
		File _imgFile = null;
		String _fileName = "";
		
		if(imgName!=null&&!"".equals(imgName)){
			File forder1 = new File(path);
			if(forder1.exists()){
			}else{
				forder1.mkdirs();
			}
			_fileName = generateDateAndRadom() + "." + ext;
			_imgFile = new File(path,_fileName);
			try {
				imgFile.transferTo(_imgFile);
				//压缩图片到smallPic目录
				if(limitType&&path!=null&&!path.equals("")&&compressPath!=null&&!compressPath.equals("")){
					CompressPic cp = new CompressPic();
					cp.setInputDir(path);
					cp.setOutputDir(compressPath);
					cp.setInputFileName(_imgFile.getName());
					cp.setOutputFileName(_imgFile.getName());
					cp.compressPic();
				}
			} catch (Exception e) {
				throw new Exception("上传图片保存本地图片失败，源文件名：" + imgName);
			}
		}
		return _fileName;
	}
	
	public ReturnAjax saveImgAjax(String folder,String file,String fileName,String compressPath,boolean limitType)throws Exception{
		ReturnAjax rt = new ReturnAjax();
		String ext = fileName.substring(fileName.lastIndexOf("."));
		long fileSize = file.length();
		Log.debug("文件大小：" + Math.floor(fileSize/1024));
		if(fileSize==0){
			return null;
		}
		if(limitType){
			if(fileSize>20*1024*1024){
				throw new FileUploadException("上传文件过大");
			}
			List<String> fileTypes = new ArrayList<String>();
			fileTypes.add("jpg");
			fileTypes.add("jpeg");
			fileTypes.add("bmp");
			fileTypes.add("gif");
			fileTypes.add("png");
			if(!fileTypes.contains(ext)){
				throw new Exception("上传文件格式不支持");
			}
		}else{
			if(fileSize>200*1024*1024){
				throw new FileUploadException("上传图片过大");
			}
		}
		try {
			String _fileName = generateDateAndRadom() + ext;
			Base64File.decode(file, folder + File.separator, _fileName);
			Log.debug("上传路径："+folder+";上传名称：" + _fileName);
			//压缩图片到smallPic目录
			if(limitType&&folder!=null&&!folder.equals("")&&compressPath!=null&&!compressPath.equals("")){
				CompressPic cp = new CompressPic();
				cp.setInputDir(folder);
				cp.setOutputDir(compressPath);
				cp.setInputFileName(_fileName);
				cp.setOutputFileName(_fileName);
				cp.compressPic();
			}
			rt.setData(_fileName);
		} catch (Exception e) {
			Log.debug(e);
			rt.setError("上传图片失败。");
			rt.setData("上传图片失败。");
		}
		return rt;
	}
	
	protected String generateDateAndRadom(){
		Date date = new Date();
		String dateStr = DateFormat.dateTimeFormat2(date);
		String r = Math.round(Math.random()*100000)+"";
		Log.debug(dateStr+";"+r);
		return "freeteam"+dateStr+"_"+r;
	}
	
	protected boolean checkImgType(String type) {
		String upperType = type.toUpperCase();
		for(String s: IMGALLOWDTYPES){
			if(upperType.equals(s)||upperType.endsWith(s)){
				return true;
			}
		}
		return false;
	}
    
	public static boolean checkEncoding(byte[] bytes, String encode) 
	{   
		String str;
		try {
			str = new String(bytes, encode);
			Log.debug("checkEncoding() str:" + str);
	        if(Arrays.equals(str.getBytes(), bytes)) 
			{   
	        	return true;    
	        }
		} catch (UnsupportedEncodingException e) {
			Log.debug(e);
		}
        return false;
	}

	static String getEncoding(byte[] bytes)
	{
		String [] encodeCheckList = {
				 "UTF-8",
				 "GBK",
				 "GB2312",
				 "ISO-8859-1",
				 "ASCII",
				 "UTF-16",
				 "GB18030",
		};
		for(int i=0; i<encodeCheckList.length; i++)
		{
			if(checkEncoding(bytes, encodeCheckList[i]) == true)
			{
				return encodeCheckList[i];
			}
		}
		return null;
    }
	
	//get charset by file content
	public static String getCharset(String path) {
		File file = new File(path);
		if(file.exists() == false)
		{
			Log.debug("getCharset() file [" + path + "] not exist");
			return null;
		}
		
		int buffSize = (int)file.length();
		
		String charset = "GBK";
		byte[] first3Bytes = new byte[3];
		try {
			boolean checked = false;
			BufferedInputStream bis = new BufferedInputStream(new FileInputStream(path));
			bis.mark(0); // 注： bis.mark(0);修改为 bis.mark(100);我用过这段代码，需要修改上面标出的地方。
			// 注：不过暂时使用正常，遂不改之
			int read = bis.read(first3Bytes, 0, 3);
			Log.printBytes(first3Bytes);
			
			if (read == -1) {
				bis.close();
				return charset; // 文件编码为 ANSI
			} else if (readByte(first3Bytes, buffSize, 0) == 0xFF && readByte(first3Bytes, buffSize, 1) == 0xFE) {
				charset = "UTF-16LE"; // 文件编码为 Unicode
				checked = true;
			} else if (readByte(first3Bytes, buffSize, 0) == 0xFE && readByte(first3Bytes, buffSize, 1) == (byte) 0xFF) {
				charset = "UTF-16BE"; // 文件编码为 Unicode big endian
				checked = true;
			} else if (readByte(first3Bytes, buffSize, 0) == 0xEF && readByte(first3Bytes, buffSize, 1) == 0xBB && readByte(first3Bytes, buffSize, 2) == 0xBF) {
				charset = "UTF-8"; // 文件编码为 UTF-8
				checked = true;
			}

			bis.reset();
			if (!checked) {
				while ((read = bis.read()) != -1) {
					//Log.printByte((byte) read);
					
					if (read >= 0xF0)
					{
						//Log.debug("read >= 0xF0");
						break;
					}
					
					if (0x80 <= read && read <= 0xBF) // 单独出现BF以下的，也算是GBK
					{
						//Log.debug("0x80 <= read && read <= 0xBF");					
						break;
					}
					
					if (0xC0 <= read && read <= 0xDF) 
					{
						//Log.debug("0xC0 <= read && read <= 0xDF");					
						read = bis.read();
						Log.printByte((byte) read);
						if (0x80 <= read && read <= 0xBF) // 双字节 (0xC0 - 0xDF)
						{
							//Log.debug("0x80 <= read && read <= 0xBF");				
							// (0x80 - 0xBF),也可能在GB编码内
							continue;
						}
						else
						{
							break;
						}
					} 
					else if (0xE0 <= read && read <= 0xEF) 
					{ 
						// 也有可能出错，但是几率较小
						//Log.debug("0xE0 <= read && read <= 0xEF");				
						read = bis.read();
						Log.printByte((byte) read);
						
						if (0x80 <= read && read <= 0xBF) {
							//Log.debug("0x80 <= read && read <= 0xBF");				

							read = bis.read();
							Log.printByte((byte) read);

							if (0x80 <= read && read <= 0xBF) 
							{
								//Log.debug("0x80 <= read && read <= 0xBF");
								charset = "UTF-8";
								break;
							} 
							else
							{
								break;
							}
						} 
						else
						{
							break;
						}
					}
				}
			}
			bis.close();
		} catch (Exception e) {
			Log.debug(e);
			charset = null;
		}
		Log.debug("getCharset() file [" + path + "] charset:" + charset);
		return charset;
	}
	
	//get charset by buff
	public static String getCharset(byte[] buff) {
		int buffSize = buff.length;
		if(buffSize <= 0)
		{
			Log.debug("getCharset() buffSize:" + buffSize);
			return null;
		}

		String charset = "GBK";
		//String charset = "UTF-8";
		int read = -1;
		try {
			boolean checked = false;			
			if (readByte(buff, buffSize, 0) == 0xFF && readByte(buff, buffSize, 1) == 0xFE) {
				charset = "UTF-16LE"; // 文件编码为 Unicode
				checked = true;
			} else if (readByte(buff, buffSize, 0) == 0xFE && readByte(buff, buffSize, 1) == (byte) 0xFF) {
				charset = "UTF-16BE"; // 文件编码为 Unicode big endian
				checked = true;
			} else if (readByte(buff, buffSize, 0) == 0xEF && readByte(buff, buffSize, 1) == 0xBB && readByte(buff, buffSize, 2) == 0xBF) {
				charset = "UTF-8"; // 文件编码为 UTF-8
				checked = true;
			}

			//reset to buff 0
			int index = 0;
			if (!checked) {
				while ((read = readByte(buff, buffSize, index++)) != -1) 
				{
					//Log.printByte((byte) read);
					
					if (read >= 0xF0) 
					{
						//Log.debug("read >= 0xF0");
						break;
					}

					if (0x80 <= read && read <= 0xBF) // 单独出现BF以下的，也算是GBK
					{
						//Log.debug("0x80 <= read && read <= 0xBF");
						break;
					}
					
					if (0xC0 <= read && read <= 0xDF) 
					{
						//Log.debug("0xC0 <= read && read <= 0xDF");
						
						read = readByte(buff, buffSize, index++);
						Log.printByte((byte) read);
						
						if (0x80 <= read && read <= 0xBF) // 双字节 (0xC0 - 0xDF)
						{
							//Log.debug("0x80 <= read && read <= 0xBF");
							// (0x80 - 0xBF),也可能在GB编码内
							continue;
						}
						else
						{
							break;
						}
					} 
					else if (0xE0 <= read && read <= 0xEF) 
					{ 	
						// 也有可能出错，但是几率较小
						//Log.debug("0xE0 <= read && read <= 0xEF");
						
						read = readByte(buff, buffSize, index++);
						Log.printByte((byte) read);
						
						if (0x80 <= read && read <= 0xBF) 
						{
							//Log.debug("0x80 <= read && read <= 0xBF");
							
							read = readByte(buff, buffSize, index++);
							Log.printByte((byte) read);
							
							if (0x80 <= read && read <= 0xBF) 
							{
								//Log.debug("0x80 <= read && read <= 0xBF");
								charset = "UTF-8";
								break;
							} 
							else
							{
								break;
							}
						} 
						else
						{
							break;
						}
					}
				}
			}
		} catch (Exception e) {
			Log.debug(e);
			charset = null;
		}
		Log.debug("\ngetCharset() charset:" + charset);
		return charset;		
	}
	
	private static int readByte(byte [] buff, int buffSize, int index)
	{
		if(index < buffSize)
		{
			return (int)(buff[index] & 0xFF);
		}
		return -1;
	}
	
    protected static String getEncodeOfBuffer(byte[] buffer, int size) {
		// TODO Auto-generated method stub
		int encodeDetectBufLen = 0;
		byte [] encodeDetectBuf = null;

		if(size < 2)
		{
			return null;
		}
		
		if(size < 600)
		{
			encodeDetectBufLen = size;
			encodeDetectBuf = new byte[encodeDetectBufLen];
		}
		else
		{
			encodeDetectBufLen = 600;
			encodeDetectBuf = new byte[encodeDetectBufLen];
		}
		System.arraycopy(buffer, 0, encodeDetectBuf, 0, encodeDetectBufLen);
		String encode = getEncoding(encodeDetectBuf);
		Log.debug("getEncodeOfBuffer encode:[" + encode + "]");	

		return encode;
	}
	
	/**
	 * 获取文件编码格式
	 * @param filePath
	 * @return UTF-8/Unicode/UTF-16BE/GBK
	 * @throws Exception
	 */
	public static String getFileEncode(String filePath)
	{
        String charsetName = null;
        try 
        {
            File file = new File(filePath);
            CodepageDetectorProxy detector = CodepageDetectorProxy.getInstance();
            detector.add(new ParsingDetector(false));
            detector.add(JChardetFacade.getInstance());
            detector.add(ASCIIDetector.getInstance());
            detector.add(UnicodeDetector.getInstance());
            java.nio.charset.Charset charset = null;
            charset = detector.detectCodepage(file.toURI().toURL());
            if (charset != null) 
            {
                charsetName = charset.name();
            }
        }
        catch (Exception ex) 
        {
        	Log.info(ex);
            return null;
        }
        return charsetName;
	}

	public static String convertWpsSuffixToOfficeSuffix(String fileSuffix) {
		switch(fileSuffix)
		{
		case "wps":
			return "doc";
		case "et":
			return "xls";
		case "dps":
			return "ppt";
		}
		return fileSuffix;
	}

	/**
	 * 按「文件魔数」推断 Office 文件的**真实**格式，无法判定时回退到扩展名映射（wps→doc / et→xls / dps→ppt）。
	 *
	 * <p><b>为什么需要</b>：WPS 三件套（.wps/.et/.dps）与"改了后缀的 Office 文件"只靠后缀分不出真实格式——
	 * 内容可能是 OLE 老格式（doc/xls/ppt），也可能是 OOXML 新格式（zip 包）。只按后缀分发会让
	 * {@code OfficeExtract} 的 switch 落空（wps/et/dps 没有分支）→ 静默读到空内容。
	 * 魔数优先于后缀，与 {@code OfficeBase.detectActualFormat} 口径一致。</p>
	 *
	 * <p>本方法不会抛异常：任何读取/解析失败都退回「后缀映射」的结果。</p>
	 *
	 * @param filePath   文件真实路径（加密仓库需传解密后的临时文件）
	 * @param fileSuffix 文件后缀（小写，来自 {@link #getFileSuffix(String)}）
	 * @return doc/docx/xls/xlsx/ppt/pptx 之一；无法判定时返回后缀映射结果（原样）
	 */
	public static String detectOfficeActualFormat(String filePath, String fileSuffix) {
		String mapped = convertWpsSuffixToOfficeSuffix(fileSuffix);
		if (filePath == null) {
			return mapped;
		}

		byte[] head = new byte[8];
		int len = 0;
		FileInputStream fis = null;
		try {
			fis = new FileInputStream(filePath);
			len = fis.read(head);
		} catch (Exception e) {
			return mapped;
		} finally {
			if (fis != null) {
				try {
					fis.close();
				} catch (IOException e) {
					//忽略
				}
			}
		}

		if (len >= 4) {
			//ZIP（PK\x03\x04）→ OOXML：用包内目录判断 Word/Excel/PowerPoint
			if ((head[0] & 0xFF) == 0x50 && (head[1] & 0xFF) == 0x4B
					&& (head[2] & 0xFF) == 0x03 && (head[3] & 0xFF) == 0x04) {
				String byZip = detectOoxmlFormat(filePath);
				return (byZip != null) ? byZip : mapped;
			}
			//OLE 复合文档（D0 CF 11 E0 A1 B1 1A E1）→ 看内部流名
			if (len >= 8 && (head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
					&& (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0
					&& (head[4] & 0xFF) == 0xA1 && (head[5] & 0xFF) == 0xB1
					&& (head[6] & 0xFF) == 0x1A && (head[7] & 0xFF) == 0xE1) {
				String byOle = detectOleByStreams(filePath);
				return (byOle != null) ? byOle : mapped;
			}
		}
		return mapped;
	}

	/**
	 * OOXML（zip 包）→ 按包内顶层目录判断：word/ → docx，xl/ → xlsx，ppt/ → pptx。
	 *
	 * <p>与 {@link #detectOfficeActualFormat} 的区别：本方法**只看包内容，不做后缀兜底**——
	 * 不是有效 OOXML 包（或既不是 Word 也不是 Excel/PowerPoint）时返回 {@code null}。
	 * 写入侧自检用这个（“文件头是 PK”不等于“是个合法的 docx”）。</p>
	 *
	 * @return docx/xlsx/pptx；不是可识别的 OOXML 包返回 null
	 */
	public static String detectOoxmlFormat(String filePath) {
		ZipFile zip = null;
		try {
			zip = new ZipFile(filePath);
			Enumeration<? extends ZipEntry> entries = zip.entries();
			while (entries.hasMoreElements()) {
				String entryName = entries.nextElement().getName();
				if (entryName.startsWith("word/")) {
					return "docx";
				}
				if (entryName.startsWith("xl/")) {
					return "xlsx";
				}
				if (entryName.startsWith("ppt/")) {
					return "pptx";
				}
			}
		} catch (Exception e) {
			return null;
		} finally {
			if (zip != null) {
				try {
					zip.close();
				} catch (IOException e) {
					//忽略
				}
			}
		}
		return null;
	}

	/** OLE 复合文档 → 按内部流名判断：WordDocument→doc，Workbook/Book→xls，PowerPoint Document→ppt */
	private static String detectOleByStreams(String filePath) {
		POIFSFileSystem fs = null;
		try {
			fs = new POIFSFileSystem(new File(filePath));
			if (fs.getRoot().hasEntry("WordDocument")) {
				return "doc";
			}
			if (fs.getRoot().hasEntry("Workbook") || fs.getRoot().hasEntry("Book")) {
				return "xls";
			}
			if (fs.getRoot().hasEntry("PowerPoint Document")) {
				return "ppt";
			}
		} catch (Exception e) {
			return null;
		} finally {
			if (fs != null) {
				try {
					fs.close();
				} catch (Exception e) {
					//忽略
				}
			}
		}
		return null;
	}
}
