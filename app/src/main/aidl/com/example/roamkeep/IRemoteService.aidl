package com.example.roamkeep;

/**
 * UI 进程（主进程）与后台网络进程（:net）之间唯一的桥：
 * 全部用 JSON 字符串通信，method 是命令/查询名称，args 是 JSON；返回也是 JSON 字符串。
 */
interface IRemoteService {
    String request(String method, String args);
}
