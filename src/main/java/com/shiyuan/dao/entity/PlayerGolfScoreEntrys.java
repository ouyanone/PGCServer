package com.shiyuan.dao.entity;

import com.fasterxml.jackson.annotation.JsonProperty;

public class PlayerGolfScoreEntrys {
	
	String name;
	@JsonProperty("fName") // Jackson 3 does not read getfName() as a getter
	String fName;
	@JsonProperty("lName") // Jackson 3 does not read getlName() as a getter
	String lName;
	String weChatName;
	
	public String getName() {
		return name;
	}
	public void setName(String name) {
		this.name = name;
	}
	public String getfName() {
		return fName;
	}
	public void setfName(String fName) {
		this.fName = fName;
	}
	public String getlName() {
		return lName;
	}
	public void setlName(String lName) {
		this.lName = lName;
	}
	public String getWeChatName() {
		return weChatName;
	}
	public void setWeChatName(String weChatName) {
		this.weChatName = weChatName;
	}

}
