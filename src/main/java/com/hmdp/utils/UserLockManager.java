package com.hmdp.utils;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class UserLockManager {
    private static final Map<Long, ReentrantLock> USER_LOCK_MAP = new ConcurrentHashMap<>();

    public static ReentrantLock getLock(Long userId) {
        return USER_LOCK_MAP.computeIfAbsent(userId, k -> new ReentrantLock());
    }

    public static void removeLock(Long userId) {
        ReentrantLock lock = USER_LOCK_MAP.get(userId);
        // 锁空闲才删除，防止并发误删
        if (lock != null && !lock.isLocked()) {
            USER_LOCK_MAP.remove(userId);
        }
    }
}

