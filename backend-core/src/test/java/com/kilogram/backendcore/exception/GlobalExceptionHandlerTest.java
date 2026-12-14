package com.kilogram.backendcore.exception;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    record Body(@NotBlank(message = "name is required") String name) {}

    @RestController
    static class FakeController {
        @GetMapping("/t/not-found")
        String notFound() { throw new NotFoundException("Post not found"); }

        @GetMapping("/t/forbidden")
        String forbidden() { throw new ForbiddenException("Not your post"); }

        @GetMapping("/t/too-many")
        String tooMany() { throw new TooManyRequestsException(42); }

        @GetMapping("/t/conflict")
        String conflict() { throw new DataIntegrityViolationException("Duplicate entry for key PRIMARY"); }

        @GetMapping("/t/boom")
        String boom() { throw new RuntimeException("secret sql: select * from users"); }

        @GetMapping("/t/too-large")
        String tooLarge() { throw new MaxUploadSizeExceededException(1024); }

        @GetMapping("/t/constraint")
        String constraint() { throw new ConstraintViolationException("size: must be <= 50", Set.of()); }

        @GetMapping("/t/page")
        String page(@RequestParam(defaultValue = "0") @Min(0) int page,
                    @RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) {
            return "ok";
        }

        @GetMapping("/t/required")
        String required(@RequestParam("q") String q) { return q; }

        @PostMapping("/t/body")
        String body(@Valid @RequestBody Body body) { return "ok"; }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new FakeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void notFoundExceptionMapsTo404() throws Exception {
        mvc.perform(get("/t/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Post not found"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void forbiddenExceptionMapsTo403() throws Exception {
        mvc.perform(get("/t/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Not your post"));
    }

    @Test
    void tooManyRequestsMapsTo429WithRetryAfterHeader() throws Exception {
        mvc.perform(get("/t/too-many"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.message").value("Too many login attempts. Please try again later."));
    }

    @Test
    void tooManyRequestsExposesRetryAfterSeconds() {
        assertEquals(42, new TooManyRequestsException(42).getRetryAfterSeconds());
    }

    @Test
    void dataIntegrityViolationMapsTo409WithoutLeakingDetails() throws Exception {
        mvc.perform(get("/t/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Resource conflict"))
                .andExpect(content().string(not(containsString("Duplicate"))));
    }

    @Test
    void unexpectedExceptionMapsTo500WithoutLeakingMessage() throws Exception {
        mvc.perform(get("/t/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"))
                .andExpect(content().string(not(containsString("secret sql"))));
    }

    @Test
    void wrongHttpMethodStaysAs405NotAs500() throws Exception {
        mvc.perform(post("/t/not-found"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    void unknownPathStaysAs404NotAs500() throws Exception {
        mvc.perform(get("/t/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void malformedJsonMapsTo400() throws Exception {
        mvc.perform(post("/t/body").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void unsupportedMediaTypeStaysAs415() throws Exception {
        mvc.perform(post("/t/body").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));
    }

    @Test
    void beanValidationOnBodyKeepsExistingShape() throws Exception {
        mvc.perform(post("/t/body").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.message").value("Invalid input data"))
                .andExpect(jsonPath("$.validationErrors.name").value("name is required"));
    }

    @Test
    void methodParameterValidationMapsTo400WithValidationErrorsByParamName() throws Exception {
        mvc.perform(get("/t/page").param("size", "100000000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.validationErrors.size").exists());
    }

    @Test
    void validParametersPass() throws Exception {
        mvc.perform(get("/t/page").param("size", "50").param("page", "0")).andExpect(status().isOk());
        mvc.perform(get("/t/page")).andExpect(status().isOk());
    }

    @Test
    void parameterTypeMismatchMapsTo400() throws Exception {
        mvc.perform(get("/t/page").param("size", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.size").exists());
    }

    @Test
    void missingRequestParameterMapsTo400() throws Exception {
        mvc.perform(get("/t/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.q").exists());
    }

    @Test
    void constraintViolationExceptionMapsTo400() throws Exception {
        mvc.perform(get("/t/constraint"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"));
    }

    @Test
    void maxUploadSizeMapsTo413() throws Exception {
        mvc.perform(get("/t/too-large"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413));
    }
}
