package com.holarag.core.objectstore;

/**
 * 对象存储访问失败。
 */
public class ObjectStoreException extends RuntimeException {

    public ObjectStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
