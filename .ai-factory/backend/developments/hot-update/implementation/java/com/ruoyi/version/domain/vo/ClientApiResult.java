package com.ruoyi.version.domain.vo;

/**
 * 客户端统一响应（code=0 表示成功）
 */
public class ClientApiResult<T> {

    private int code;
    private String message;
    private T data;

    public static <T> ClientApiResult<T> success(T data) {
        ClientApiResult<T> result = new ClientApiResult<>();
        result.code = 0;
        result.message = "success";
        result.data = data;
        return result;
    }

    public static <T> ClientApiResult<T> fail(int code, String message) {
        ClientApiResult<T> result = new ClientApiResult<>();
        result.code = code;
        result.message = message;
        return result;
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }
}
