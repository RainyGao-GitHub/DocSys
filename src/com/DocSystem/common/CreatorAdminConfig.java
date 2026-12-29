package com.DocSystem.common;

import java.io.Serializable;
import java.util.concurrent.ConcurrentHashMap;

//自治空间配置：标记为自治空间的目录列表（key为"/path/name"格式，仅作用于在该目录下直接创建的文件和目录）
public class CreatorAdminConfig implements Serializable {
	/**
	 *
	 */
	private static final long serialVersionUID = 1L;

	public String checkSum;	//For cluster deploy usage
	public ConcurrentHashMap<String, Integer> creatorAdminHashMap = null;
}
