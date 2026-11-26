package com.DocSystem.agent.orchestrator;

import com.alibaba.fastjson.JSON;
import com.DocSystem.agent.entity.TaskEntity;
import com.DocSystem.agent.entity.TaskEntity.TaskStatus;
import com.DocSystem.agent.repository.TaskRepository;
import com.DocSystem.agent.util.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Persists task states for the request-scoped legacy orchestration.
 * Retry metadata is retained, but there is no background task consumer or replay.
 */
@Service
public class TaskQueueService {

    private static final Logger log = LoggerFactory.getLogger(TaskQueueService.class);

    @Value("${agent.task-retry.timeout-minutes:5}")
    private int timeoutMinutes;

    @Value("${agent.task-retry.max-retries:3}")
    private int maxRetries;

    @Autowired(required = false)
    private TaskRepository taskRepository;

    /**
     * Enqueue a new task.
     * Per D-09: Save to MySQL with pending status.
     */
    @Transactional
    public String enqueue(String taskType, String sessionId, Map<String, String> params, String metadataJson) {
        String taskId = UUID.randomUUID().toString();
        LocalDateTime timeoutAt = LocalDateTime.now().plusMinutes(timeoutMinutes);

        TaskEntity task = new TaskEntity()
                .withTaskId(taskId)
                .withSessionId(sessionId)
                .withTaskType(taskType)
                .withTaskParams(params != null ? JSON.toJSONString(params) : null)
                .withStatus(TaskStatus.PENDING)
                .withRetryCount(0)
                .withMaxRetries(maxRetries)
                .withTimeoutAt(timeoutAt)
                .withMetadata(metadataJson);

        task.setCreatedAt(LocalDateTime.now());
        taskRepository.insert(task);

        log.info("Task enqueued: taskId={}, type={}, timeoutAt={}", taskId, taskType, timeoutAt);
        return taskId;
    }

    /**
     * Mark task as running.
     * Per D-09: pending -> running transition.
     */
    @Transactional
    public void markRunning(String taskId) {
        TaskEntity task = taskRepository.selectByTaskId(taskId);
        if (task != null) {
            task.withStatus(TaskStatus.RUNNING)
                .withStartedAt(LocalDateTime.now())
                .withTimeoutAt(LocalDateTime.now().plusMinutes(timeoutMinutes));
            taskRepository.updateById(task);
            log.debug("Task marked running: taskId={}", taskId);
        }
    }

    /**
     * Mark task as completed.
     * Per D-09: running -> completed transition.
     * Filters emoji characters from result to prevent database charset issues.
     */
    @Transactional
    public void markCompleted(String taskId, String result) {
        TaskEntity task = taskRepository.selectByTaskId(taskId);
        if (task != null) {
            task.withStatus(TaskStatus.COMPLETED)
                .withResult(StringUtils.truncateAndFilter(result, 5000))
                .withCompletedAt(LocalDateTime.now());
            taskRepository.updateById(task);
            log.info("Task completed: taskId={}", taskId);
        }
    }

    /**
     * Record failure and remaining retry eligibility without scheduling execution.
     * Filters emoji characters from error messages to prevent database charset issues.
     */
    @Transactional
    public void markFailed(String taskId, String errorMessage) {
        TaskEntity task = taskRepository.selectByTaskId(taskId);
        if (task != null) {
            int newRetryCount = task.getRetryCount() + 1;
            String filteredError = StringUtils.truncateAndFilter(errorMessage, 2000);

            if (newRetryCount < task.getMaxRetries()) {
                // Preserve the persisted retry state used by existing task records.
                task.withStatus(TaskStatus.RETRY_PENDING)
                    .withRetryCount(newRetryCount)
                    .withErrorMessage(filteredError)
                    .withCompletedAt(LocalDateTime.now())
                    .withTimeoutAt(LocalDateTime.now().plusMinutes(timeoutMinutes));
                taskRepository.updateById(task);
                log.warn("Task marked retry pending: taskId={}, retryCount={}/{}, error={}",
                        taskId, newRetryCount, task.getMaxRetries(), filteredError);
            } else {
                // Max retries exhausted
                task.withStatus(TaskStatus.FAILED)
                    .withRetryCount(newRetryCount)
                    .withErrorMessage(filteredError)
                    .withCompletedAt(LocalDateTime.now());
                taskRepository.updateById(task);
                log.error("Task failed permanently: taskId={}, retries exhausted, error={}",
                        taskId, filteredError);
            }
        }
    }

    /**
     * Get task by ID.
     */
    public TaskEntity getTask(String taskId) {
        return taskRepository.selectByTaskId(taskId);
    }
}
