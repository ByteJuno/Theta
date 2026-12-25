# Automation tasks and conversation timelines

[Home](../README_EN.md) · [简体中文](AUTOMATION.md)

Open **Settings → Scheduled tasks** to run a daily project review or react to a device event. If you only need to wait for a command in the current conversation, ask the assistant to wake that conversation when the process exits.

## First task: alert me when the battery drops to 20%

1. Verify a working chat model in **Settings → Providers and models**. Open **Tasks** in the sidebar and choose **New scheduled task**.
2. Choose **Event → Battery level → Drops to or below threshold**. Enter `20`, keep the default 15-minute cooldown and set the trigger limit to `1` for this example.
3. Name the task and choose the model. Try the prompt “Report the battery percentage from the event in one sentence and remind me to charge.” Select **No general tools** for this example. Select delivery on every run and allow Theta to post notifications.
4. Save and choose **Test run** to check the model and output. A test run calls the model but does not simulate a battery change. The model may have no percentage to report.
5. Wait for a real transition. A drop from 21% to 20% qualifies. A further drop from 20% to 19% does not. The first battery reading sets the baseline. The task pauses when it reaches the limit. Enabling a capped task again resets the count.

## Choose a trigger

**Schedule** supports one-time, daily, selected weekdays, fixed intervals from five minutes to seven days, and numeric five-field cron. For example, `0 9 * * 1-5` runs at 09:00 Monday through Friday in the task's time zone. Missed runs can be skipped, caught up within a time window, or caught up without a time limit. Check exact alarm access if you need precise wakeups.

**Event** listens while the Theta process is running. Review background restrictions on your device. Events that occur while the process is stopped may be lost. Schedule catch-up rules do not replay them.

| Event | Match | If nothing happens |
|---|---|---|
| Charging | Power connected or disconnected | Change the power state after saving. |
| Battery level | Cross a threshold from 1% to 100% in either direction | Check that the previous reading was on the opposite side. |
| Network | Connect or disconnect any network, Wi-Fi or cellular | Initial network state does not count as a new connection. |
| Bluetooth | Connect or disconnect, optionally matching a device name or address | Check Nearby devices permission and the filter. |
| Notification | Filter apps, then optionally match a keyword in the title, body or app name, ignoring case | Enable both Android notification access and notification reading inside Theta. |
| App opened | Bring an app to the foreground. Supply at least one package name, separating multiple names with commas. | Check that Theta's accessibility service is connected and the package matches. |

- Cooldown accepts 0–1440 minutes and defaults to 15. Leave the trigger limit blank for unlimited runs or enter 1–10,000. Quiet hours suppress matching events. New events do not stack up while a run is active or another event is pending.
- Theta ignores its own notifications and foreground transitions to itself. Reading notifications from other apps and posting task results require separate permissions.
- **Review what goes to the model.** Event metadata precedes the task prompt and can include notification titles and text, app names and device addresses. Limit the sources and tools you allow. Keyword filters do not redact message bodies. Matching runs locally, but executing the task can incur model charges.

## Find a result and manage its history

| Goal | What to do |
|---|---|
| Keep runs together | **Show timeline in sidebar** defaults to on for new tasks. Each task gets one row. Unbound tasks appear under **Scheduled tasks · N**, initially collapsed. A group binding can still show a timeline when the switch is off. To hide it from the sidebar, clear the binding as well. Results remain available from task details and notifications. |
| Organize by project | Choose a **Session group**. The task uses its project instructions and working directory. Deleting the group clears the binding. |
| Review a result | Open a notification or timeline entry. Previewing it keeps it out of the regular chat list. Return to the timeline to review statuses and summaries by date. |
| Keep a conversation | Select **Save to chats** or send a follow-up. A bound task uses its assigned group. |
| Carry context across runs | Each run starts a separate conversation by default. **Continue same conversation** appends runs to one history. This can increase context usage. The task may report busy while you are using the conversation. |
| Limit old archives | **Archive retention** defaults to 20 for independent runs. Choose 10, 20, 50, 100 or unlimited. Automatic cleanup skips saved chats, pinned items, runs needing attention, active sessions and the current preview. |
| Avoid duplicate checks | **Skip unchanged archive** defaults to on. A successful check can keep just the run log when an important-change report explicitly says nothing changed, or when two consecutive successful summaries match under change-based delivery. This excludes test runs and shared conversations. |

## Manage tasks through a tool

Ask the assistant in an interactive chat to manage tasks. The `host/scheduled_tasks` tool accepts `list`, `create`, `update`, `delete` and `run_now`. These example arguments require a default chat model and create a disabled task so you can review the rule before enabling it.

```json
{
  "action": "create",
  "name": "Low battery reminder",
  "prompt": "Report the battery percentage from the event and remind me to charge.",
  "trigger_kind": "battery",
  "trigger_edge": "at_or_below",
  "battery_percent": 20,
  "cooldown_minutes": 15,
  "max_triggers": 1,
  "tool_groups": [],
  "show_in_sidebar": true,
  "enabled": false
}
```

Use the ID from `list` as `task_id` for updates, deletion or an immediate trial. A successful `run_now` response confirms queuing. Check task details for the result. Unattended runs cannot use this tool to create more tasks. See [ScheduledTaskManageTool.kt](../app/src/main/kotlin/io/github/bytejuno/thetacore/automation/ScheduledTaskManageTool.kt) for the schema and [TaskEventTrigger.kt](../app/src/main/kotlin/io/github/bytejuno/thetacore/automation/TaskEventTrigger.kt) for matching rules.
