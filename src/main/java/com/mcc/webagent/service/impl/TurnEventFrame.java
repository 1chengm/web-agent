package com.mcc.webagent.service.impl;

/**
 * 序列化后的单条 SSE 事件帧值对象（由 {@link TurnEventStreamStore} 与 {@link TurnSseBroadcaster} 共享）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
record TurnEventFrame(int seq, String type, String payloadJson) {
}
