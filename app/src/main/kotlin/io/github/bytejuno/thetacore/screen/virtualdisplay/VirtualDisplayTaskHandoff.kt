package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.annotation.SuppressLint
import android.app.TaskInfo
import android.os.IBinder
import android.view.Display
import java.lang.reflect.InvocationTargetException

internal data class VirtualTaskCandidate(
    val taskId: Int,
    val displayId: Int,
    val packageName: String,
    val visible: Boolean = true,
    val running: Boolean = true,
)

internal data class TaskHandoffResult(
    val ok: Boolean,
    val code: String,
    val taskId: Int = -1,
)

/**
 * Selects the root task on [virtualDisplayId] to migrate onto Display 0.
 * Strictly ignores Display 0 and non-running tasks so an older main-screen task is never chosen.
 */
internal fun selectVirtualTaskForMain(
    candidates: List<VirtualTaskCandidate>,
    virtualDisplayId: Int,
    expectedPackage: String?,
): VirtualTaskCandidate? {
    if (virtualDisplayId <= Display.DEFAULT_DISPLAY) return null
    val normalizedPkg = expectedPackage?.trim().orEmpty()
    val onVirtual = candidates.filter {
        it.taskId > 0 && it.displayId == virtualDisplayId && it.running
    }
    if (onVirtual.isEmpty()) return null
    if (normalizedPkg.isNotEmpty()) {
        onVirtual.firstOrNull { it.visible && it.packageName == normalizedPkg }?.let { return it }
    }
    onVirtual.firstOrNull { it.visible }?.let { return it }
    if (normalizedPkg.isNotEmpty()) {
        onVirtual.firstOrNull { it.packageName == normalizedPkg }?.let { return it }
    }
    return onVirtual.first()
}

@SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
internal fun resolveActivityTaskManager(): Any? {
    val binderProxy = runCatching {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager.getMethod("getService", String::class.java)
            .invoke(null, "activity_task") as? IBinder ?: return@runCatching null
        val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
        stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }.getOrNull()
    if (binderProxy != null) return binderProxy

    return runCatching {
        Class.forName("android.app.ActivityTaskManager")
            .getMethod("getService")
            .invoke(null)
    }.getOrNull()
}

/**
 * Moves the active root task from [virtualDisplayId] onto Display 0 via ActivityTaskManager,
 * preserving the app's live task and page state. Intended for supervised app_process execution.
 */
@SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
internal fun moveVirtualTaskToMainDisplay(
    atmService: Any?,
    virtualDisplayId: Int,
    expectedPackage: String?,
): TaskHandoffResult {
    if (virtualDisplayId <= Display.DEFAULT_DISPLAY) {
        return TaskHandoffResult(ok = false, code = "INVALID_DISPLAY_ID")
    }
    if (atmService == null) {
        return TaskHandoffResult(ok = false, code = "ATM_UNAVAILABLE")
    }

    val (candidates, queryError) = queryVirtualTaskCandidates(atmService, virtualDisplayId)
    val selected = selectVirtualTaskForMain(candidates, virtualDisplayId, expectedPackage)
        ?: return TaskHandoffResult(
            ok = false,
            code = if (queryError.isNotBlank() && candidates.isEmpty()) "TASK_QUERY_FAILED" else "TASK_NOT_FOUND",
        )

    val moveMethod = atmService.javaClass.methods.firstOrNull {
        it.name == "moveRootTaskToDisplay" &&
            it.parameterCount == 2 &&
            it.parameterTypes[0] == Int::class.javaPrimitiveType &&
            it.parameterTypes[1] == Int::class.javaPrimitiveType
    } ?: return TaskHandoffResult(ok = false, code = "MOVE_METHOD_NOT_FOUND", taskId = selected.taskId)

    try {
        moveMethod.invoke(atmService, selected.taskId, Display.DEFAULT_DISPLAY)
    } catch (_: Exception) {
        return TaskHandoffResult(ok = false, code = "MOVE_EXCEPTION", taskId = selected.taskId)
    }

    runCatching {
        atmService.javaClass.methods.firstOrNull {
            it.name == "setFocusedRootTask" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }?.invoke(atmService, selected.taskId)
    }

    return TaskHandoffResult(ok = true, code = "OK", taskId = selected.taskId)
}

private fun queryVirtualTaskCandidates(
    atmService: Any,
    virtualDisplayId: Int,
): Pair<List<VirtualTaskCandidate>, String> {
    val methods = atmService.javaClass.methods
    var lastError = ""

    val rootTasksMethod = methods.firstOrNull {
        it.name == "getAllRootTaskInfosOnDisplay" &&
            it.parameterCount == 1 &&
            it.parameterTypes[0] == Int::class.javaPrimitiveType
    }
    if (rootTasksMethod != null) {
        try {
            val list = rootTasksMethod.invoke(atmService, virtualDisplayId) as? List<*>
            if (list != null) {
                val mapped = list.mapNotNull {
                    extractVirtualTaskCandidate(it, fallbackDisplayId = virtualDisplayId, useParentRootTask = false)
                }
                if (mapped.isNotEmpty()) return mapped to ""
            }
        } catch (error: Exception) {
            lastError = ((error as? InvocationTargetException)?.cause ?: error).javaClass.simpleName
        }
    }

    val getTasksMethod = methods.firstOrNull {
        it.name == "getTasks" && it.parameterCount == 4
    } ?: methods.firstOrNull {
        it.name == "getTasks" && it.parameterCount == 3
    } ?: methods.firstOrNull {
        it.name == "getTasks" && it.parameterCount == 1
    }
    if (getTasksMethod != null) {
        try {
            val list = when (getTasksMethod.parameterCount) {
                4 -> getTasksMethod.invoke(atmService, 50, false, false, virtualDisplayId)
                3 -> getTasksMethod.invoke(atmService, 50, false, false)
                1 -> getTasksMethod.invoke(atmService, 50)
                else -> null
            } as? List<*>
            if (list != null) {
                val mapped = list.mapNotNull {
                    extractVirtualTaskCandidate(it, fallbackDisplayId = Display.INVALID_DISPLAY, useParentRootTask = true)
                }
                return mapped to lastError
            }
        } catch (error: Exception) {
            lastError = ((error as? InvocationTargetException)?.cause ?: error).javaClass.simpleName
        }
    }

    return emptyList<VirtualTaskCandidate>() to lastError
}

private fun extractVirtualTaskCandidate(
    raw: Any?,
    fallbackDisplayId: Int,
    useParentRootTask: Boolean,
): VirtualTaskCandidate? {
    if (raw == null) return null
    val leafId = (raw as? TaskInfo)?.taskId ?: readTaskInt(raw, "taskId") ?: return null
    val parentId = if (useParentRootTask) readTaskInt(raw, "parentTaskId") ?: -1 else -1
    val effectiveId = if (parentId > 0) parentId else leafId
    val displayId = readTaskInt(raw, "displayId") ?: fallbackDisplayId
    val pkg = readTaskPackage(raw)
    val visible = readTaskBoolean(raw, "visible")
        ?: readTaskBoolean(raw, "isVisible")
        ?: readTaskBoolean(raw, "isVisibleRequested")
        ?: true
    val isRunning = readTaskBoolean(raw, "isRunning")
    val hasActivity = if (raw is TaskInfo) {
        raw.topActivity != null || raw.baseActivity != null ||
            raw.baseIntent.component != null || !raw.baseIntent.`package`.isNullOrBlank()
    } else {
        pkg.isNotEmpty()
    }
    val running = when (isRunning) {
        true -> hasActivity
        false -> false
        null -> hasActivity
    }
    return VirtualTaskCandidate(
        taskId = effectiveId,
        displayId = displayId,
        packageName = pkg,
        visible = visible,
        running = running,
    )
}

private fun readTaskPackage(raw: Any): String {
    if (raw is TaskInfo) {
        return raw.topActivity?.packageName
            ?: raw.baseActivity?.packageName
            ?: raw.baseIntent.component?.packageName
            ?: raw.baseIntent.`package`
            ?: ""
    }
    return (readTaskField(raw, "packageName") as? String)
        ?: readComponentPackageName(raw, "topActivity")
        ?: readComponentPackageName(raw, "baseActivity")
        ?: ""
}

private fun readComponentPackageName(target: Any, fieldName: String): String? {
    val component = readTaskField(target, fieldName) ?: return null
    return runCatching { component.javaClass.getMethod("getPackageName").invoke(component) as? String }.getOrNull()
}

private fun readTaskInt(target: Any, fieldName: String): Int? =
    readTaskField(target, fieldName) as? Int

private fun readTaskBoolean(target: Any, fieldName: String): Boolean? =
    readTaskField(target, fieldName) as? Boolean

private fun readTaskField(target: Any, fieldName: String): Any? {
    var clazz: Class<*>? = target.javaClass
    while (clazz != null && clazz != Any::class.java) {
        val field = runCatching { clazz.getDeclaredField(fieldName) }.getOrNull()
        if (field != null) {
            return runCatching {
                field.isAccessible = true
                field.get(target)
            }.getOrNull()
        }
        clazz = clazz.superclass
    }
    return null
}
