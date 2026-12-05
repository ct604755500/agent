package com.example.complaintassistant.domain.model;

/**
 * 已通过业务校验的催办内容，供本轮生成待确认草稿。
 *
 * @param complaintId 用户要催办的投诉单号
 * @param content 供用户审阅的催办正文
 */
public record ReminderProposal(String complaintId, String content) {}
