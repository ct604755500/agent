"use strict";

const form = document.querySelector("#conversation-form");
const userInput = document.querySelector("#user-id");
const messageInput = document.querySelector("#message");
const messages = document.querySelector("#messages");
const statusText = document.querySelector("#request-status");
const sendButton = document.querySelector("#send");

const newSessionButton = document.querySelector("#new-session");
const stopButton = document.querySelector("#stop");
const api = "api/v1/complaint-assistant";
const sessionStorageKey = "complaint-assistant-session";

const toolLabels = {
  query_complaint: "查询工单",
  assess_complaint_follow_up: "评估投诉跟进",
  search_complaint_policy: "检索规范",
  prepare_complaint_reminder: "准备催办",
  load_skill_through_path: "加载技能"
};

const complaintStatuses = {
  RECEIVED: "已受理",
  PROCESSING: "处理中",
  RESOLVED: "已处理",
  CLOSED: "已关闭"
};
const policyStatuses = {
  DISABLED: "规范检索已关闭",
  INVALID_QUERY: "规范检索词无效",
  NO_MATCH: "未找到匹配的处理规范",
  UNAVAILABLE: "规范检索暂不可用"
};

let sessionId = null;
let sessionUser = null;
let sending = false;
let activeRequest = null;

function updateStatus(state, text) {
  statusText.dataset.state = state;
  statusText.textContent = text;
}

function setSending(value) {
  sending = value;
  userInput.readOnly = value;
  messageInput.readOnly = value;
  sendButton.disabled = value;
  newSessionButton.disabled = value;
  stopButton.hidden = !activeRequest;
}

function appendText(parent, tag, text, className) {
  const child = document.createElement(tag);
  child.textContent = text;
  if (className) child.className = className;
  parent.append(child);
  return child;
}

function addMessage(role, text) {
  const item = document.createElement("article");
  item.className = "message";
  item.dataset.role = role;
  appendText(item, "p", role === "user" ? "你" : "助手", "speaker");
  appendText(item, "p", text, "message-content");
  messages.append(item);
  return item;
}

function addComplaintEvidence(message, complaint) {
  const {complaintId, status, department, lastUpdateTime} = complaint;
  const date = new Date(lastUpdateTime);
  const updated = lastUpdateTime && Number.isFinite(date.getTime())
    ? date.toLocaleString("zh-CN") : lastUpdateTime;
  const facts = ["工单 " + complaintId, complaintStatuses[status] ?? status, department, updated];
  appendText(message, "p", facts.filter(Boolean).join(" · "), "evidence");
}

function addPolicyEvidence(message, evidence) {
  if (evidence?.citations?.length) {
    const details = document.createElement("details");
    details.className = "evidence";
    appendText(details, "summary", "规范出处（" + evidence.citations.length + "）");
    const list = document.createElement("ul");
    for (const citation of evidence.citations) {
      const fields = [citation.title, citation.version, citation.section, citation.documentId];
      const item = appendText(list, "li", fields.filter(Boolean).join(" · "));
      if (citation.excerpt) appendText(item, "p", citation.excerpt);
    }
    details.append(list);
    message.append(details);
  } else if (policyStatuses[evidence?.status]) {
    appendText(message, "p", policyStatuses[evidence.status], "evidence");
  }
}

function requestError(message, traceId) {
  const trace = traceId ? "（追踪 ID " + traceId + "）" : "";
  return new Error(message + trace);
}

async function readJson(response) {
  const result = await response.json().catch(() => null);
  if (!response.ok || result?.code !== "OK" || !result.data) {
    const error = requestError(
      result?.message ?? "请求失败，请重试。",
      result?.traceId ?? response.headers.get("X-Trace-Id")
    );
    error.status = response.status;
    throw error;
  }
  return result.data;
}

async function postJson(path, userId, request) {
  let response;
  try {
    response = await fetch(path, {
      method: "POST",
      headers: {"Content-Type": "application/json", "X-User-Id": userId},
      body: JSON.stringify(request)
    });
  } catch {
    throw new Error("网络连接失败，请重试。");
  }
  return readJson(response);
}

function addCard(message, card, userId, cardSessionId) {
  if (card.type === "complaint") addComplaintEvidence(message, card.data);
  if (card.type === "policy_evidence") addPolicyEvidence(message, card.data);
  if (card.type === "reminder") addReminderCard(message, card.data, userId, cardSessionId);
}

function addReminderCard(message, draft, userId, draftSessionId) {
  if (!draft?.draftId) return;

  const card = document.createElement("section");
  card.className = "reminder-draft";
  card.setAttribute("aria-label", "催办草稿");
  appendText(card, "h2", draft.status === "DRAFT" ? "待确认的催办" : "催办");
  appendText(card, "p", "工单 " + draft.complaintId, "reminder-target");
  appendText(card, "p", draft.content, "reminder-content");
  message.append(card);
  if (draft.status === "SUBMITTED") {
    appendText(card, "p", "催办已提交，编号 " + draft.reminderId, "reminder-status");
    return;
  }
  if (draft.status === "CANCELLED") {
    appendText(card, "p", "草稿已取消", "reminder-status");
    return;
  }
  if (draft.status !== "DRAFT") return;

  const actions = document.createElement("div");
  actions.className = "reminder-actions";
  const confirm = appendText(actions, "button", "确认提交");
  const cancel = appendText(actions, "button", "取消草稿", "secondary");
  confirm.type = cancel.type = "button";
  card.append(actions);
  const resultText = appendText(card, "p", "", "reminder-status");
  resultText.setAttribute("role", "status");

  async function decide(decision) {
    if (confirm.disabled || userInput.value.trim() !== userId || sessionId !== draftSessionId) {
      return;
    }
    confirm.disabled = cancel.disabled = true;
    resultText.dataset.state = "pending";
    resultText.textContent = decision === "CONFIRM" ? "正在提交催办…" : "正在取消草稿…";

    try {
      const path = api + "/sessions/" + encodeURIComponent(draftSessionId)
        + "/reminders/" + encodeURIComponent(draft.draftId) + "/decision";
      const result = await postJson(path, userId, {decision});
      if (result.status === "SUBMITTED" && result.reminderId) {
        resultText.textContent = "催办已提交，编号 " + result.reminderId;
      } else if (result.status === "CANCELLED") {
        resultText.textContent = "草稿已取消";
      } else {
        throw new Error("暂未确认处理结果，请重试。");
      }
      resultText.dataset.state = "success";
      actions.remove();
    } catch (error) {
      resultText.dataset.state = "error";
      resultText.textContent = error.message;
    } finally {
      confirm.disabled = cancel.disabled = false;
    }
  }

  confirm.addEventListener("click", () => decide("CONFIRM"));
  cancel.addEventListener("click", () => decide("CANCEL"));
}

function rememberSession(userId, id) {
  try {
    sessionStorage.setItem(sessionStorageKey, JSON.stringify({userId, sessionId:id}));
  } catch {
    // 当前页面仍可继续会话，浏览器限制存储时省略刷新恢复。
  }
}

function forgetSession() {
  try {
    sessionStorage.removeItem(sessionStorageKey);
  } catch {
    // 浏览器限制存储时无需删除。
  }
}

function resetSession() {
  forgetSession();
  sessionId = null;
  sessionUser = null;
  messages.replaceChildren();
  updateStatus("idle", "");
}

newSessionButton.addEventListener("click", () => {
  resetSession();
  messageInput.value = "";
  messageInput.focus();
});

userInput.addEventListener("change", () => {
  if (sessionUser && userInput.value.trim() !== sessionUser) resetSession();
});

stopButton.addEventListener("click", () => activeRequest?.abort());

async function restoreSession() {
  let saved;
  try {
    saved = JSON.parse(sessionStorage.getItem(sessionStorageKey));
  } catch {
    forgetSession();
    return;
  }
  if (!saved?.sessionId || !saved.userId) return;
  sessionUser = saved.userId;
  userInput.value = saved.userId;
  setSending(true);
  updateStatus("pending", "正在读取已保存的对话…");
  try {
    const response = await fetch(api + "/sessions/" + encodeURIComponent(saved.sessionId) + "/history", {
      headers: {"X-User-Id":saved.userId}
    });
    const history = await readJson(response);
    sessionId = history.sessionId;
    for (const message of history.messages) addMessage(message.role, message.text);
    if (history.cards.length) {
      const cards = document.createElement("div");
      cards.className = "conversation-cards";
      for (const card of history.cards) addCard(cards, card, saved.userId, history.sessionId);
      messages.append(cards);
    }
    updateStatus("success", "已恢复会话");
    messages.scrollTop = messages.scrollHeight;
  } catch (error) {
    if (error.status === 404) {
      resetSession();
      return;
    }
    sessionId = saved.sessionId;
    updateStatus("error", error.message || "暂时无法读取历史，请重试。");
  } finally {
    setSending(false);
  }
}

// SSE 的一帧可能跨过多个浏览器读取块，也可能包含多行 data。
async function readEventStream(response, onEvent) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const data = [];
  try {
    for (;;) {
      const {done, value: chunk} = await reader.read();
      if (done) break;
      buffer += decoder.decode(chunk, {stream: true});
      let end;
      while ((end = buffer.indexOf("\n")) >= 0) {
        let line = buffer.slice(0, end);
        buffer = buffer.slice(end + 1);
        if (line.endsWith("\r")) line = line.slice(0, -1);
        if (!line) {
          const payload = data.join("\n");
          data.length = 0;
          if (payload) onEvent(JSON.parse(payload));
          continue;
        }
        if (line.startsWith("data:")) {
          data.push(line.slice(line.startsWith("data: ") ? 6 : 5));
        }
      }
    }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

function trackTool(progress, calls, type, event) {
  const {toolCallId, toolCallName, state} = event;
  const key = (event.source ?? "") + "/" + toolCallId;
  let item = calls.get(key);
  if (!item) {
    item = appendText(progress, "li", "");
    calls.set(key, item);
  }
  const name = toolLabels[toolCallName] ?? toolCallName ?? "工具";
  let status = "准备执行";
  if (type === "TOOL_RESULT_START") status = "执行中";
  if (type === "TOOL_RESULT_END") {
    switch (String(state ?? "").toUpperCase()) {
      case "SUCCESS": status = "已完成"; break;
      case "DENIED": status = "未获准"; break;
      case "INTERRUPTED": status = "已停止"; break;
      case "ERROR": status = "执行失败"; item.dataset.state = "error"; break;
      default: status = "已返回结果";
    }
  }
  item.textContent = name + " · " + status;
  progress.hidden = false;
}

async function streamTurn(request, userId, assistant, signal) {
  let response;
  try {
    response = await fetch(api + "/messages/stream", {
      method: "POST",
      headers: {
        "Content-Type":"application/json",
        "Accept": "text/event-stream, application/json",
        "X-User-Id":userId
      },
      body: JSON.stringify(request),
      signal
    });
  } catch (error) {
    if (signal.aborted) throw error;
    throw new Error("网络连接失败，请重试。");
  }
  if (!response.ok) await readJson(response);
  if (!response.body || !response.headers.get("Content-Type")?.includes("text/event-stream")) {
    throw requestError("服务没有返回对话事件流。", response.headers.get("X-Trace-Id"));
  }

  const content = assistant.querySelector(".message-content");
  const text = document.createTextNode("");
  content.append(text);
  const progress = document.createElement("ul");
  progress.className = "tool-progress";
  progress.hidden = true;
  assistant.append(progress);
  const calls = new Map();
  let completed = false;
  await readEventStream(response, data => {
    const {type} = data;
    switch (type) {
      case "AGENT_START":
        if (!data.source && data.sessionId) rememberSession(userId, data.sessionId);
        break;
      case "TEXT_BLOCK_DELTA":
        if (!data.source && typeof data.delta === "string") {
          assistant.hidden = false;
          text.appendData(data.delta);
          updateStatus("pending", "正在生成回复…");
        }
        break;
      case "TOOL_CALL_START":
      case "TOOL_CALL_END":
      case "TOOL_RESULT_START":
      case "TOOL_RESULT_END":
        assistant.hidden = false;
        trackTool(progress, calls, type, data);
        break;
      case "AGENT_RESULT":
        if (!data.source && Array.isArray(data.result?.content)) {
          text.data = data.result.content
            .filter(block => typeof block.text === "string")
            .map(block => block.text)
            .join("");
          if (text.length) assistant.hidden = false;
        }
        break;
      case "REQUIRE_USER_CONFIRM":
      case "REQUIRE_EXTERNAL_EXECUTION":
      case "ALL_TOOLS_DENIED":
        assistant.hidden = false;
        progress.hidden = false;
        appendText(progress, "li", type === "ALL_TOOLS_DENIED"
          ? "当前权限无法运行所需工具" : "工具需要外部操作后才能继续");
        break;
      case "CUSTOM": {
        const {name, value} = data;
        if (name === "TURN_ERROR") {
          throw requestError(value.message, response.headers.get("X-Trace-Id"));
        }
        if (name !== "TURN_COMPLETED") break;
        if (!value.sessionId) throw new Error("回复缺少会话编号，请重试。");
        sessionId = value.sessionId;
        rememberSession(userId, sessionId);
        text.data = value.text;
        assistant.hidden = false;
        for (const card of value.cards) addCard(assistant, card, userId, sessionId);
        completed = true;
        break;
      }
    }
    messages.scrollTop = messages.scrollHeight;
  });
  if (!completed) {
    throw requestError("连接已经关闭，本轮尚未确认完成。", response.headers.get("X-Trace-Id"));
  }
}

form.addEventListener("submit", async event => {
  event.preventDefault();
  if (sending) return;
  const userId = userInput.value.trim();
  const content = messageInput.value.trim();
  if (!userId || !content) {
    updateStatus("error", "请填写用户编号和消息。");
    (!userId ? userInput : messageInput).focus();
    return;
  }

  if (sessionUser !== userId) resetSession();
  sessionUser = userId;
  const request = sessionId ? {content, sessionId} : {content};
  const pendingMessage = addMessage("user", content);
  const assistant = addMessage("assistant", "");
  assistant.hidden = true;
  messages.scrollTop = messages.scrollHeight;
  const controller = new AbortController();
  activeRequest = controller;
  setSending(true);
  updateStatus("pending", "正在等待助手回复…");

  try {
    await streamTurn(request, userId, assistant, controller.signal);
    messageInput.value = "";
    updateStatus("success", "已收到回复");
  } catch (error) {
    pendingMessage.remove();
    assistant.remove();
    if (controller.signal.aborted) {
      updateStatus("idle", "已停止生成，可重新发送。");
    } else {
      updateStatus("error", error.message || "请求失败，请重试。");
    }
  } finally {
    activeRequest = null;
    setSending(false);
    messageInput.focus();
  }
});

void restoreSession();
