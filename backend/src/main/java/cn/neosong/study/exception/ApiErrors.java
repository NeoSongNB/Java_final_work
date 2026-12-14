package cn.neosong.study.exception;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    public record Failure(String code, String message, Object details) {}

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Failure> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(new Failure(
                e.code(), e.getMessage(), e.details() == null ? Map.of() : e.details()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Failure> malformed() {
        return api(ApiException.invalid("请求格式或字段类型错误"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Failure> unexpected(Exception e) {
        if (e instanceof ErrorResponse web) {
            HttpStatusCode status = web.getStatusCode();
            return ResponseEntity.status(status).body(new Failure(
                    status.value() == 404 ? "NOT_FOUND" : "INVALID_INPUT", "请求无法处理", Map.of()));
        }
        LoggerFactory.getLogger(ApiErrors.class).error("请求处理失败 ({})", e.getClass().getSimpleName());
        return api(new ApiException(500, "INTERNAL_ERROR", "服务器处理失败", null));
    }
}
