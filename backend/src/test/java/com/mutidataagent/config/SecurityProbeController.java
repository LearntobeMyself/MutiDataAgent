package com.mutidataagent.config;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅供安全规则切片测试使用的探针控制器。
 * 通过 {@code @Profile("security-test")} 限制只在安全测试切片中激活，
 * 避免被 @SpringBootTest（默认 profile）的组件扫描拾取，从而与真实控制器产生映射冲突。
 */
@RestController
@RequestMapping("/api")
@Profile("security-test")
public class SecurityProbeController {

    @GetMapping("/health")
    public String health() {
        return "ok";
    }

    @PostMapping("/ask")
    public String ask() {
        return "ask";
    }

    @GetMapping("/documents")
    public String list() {
        return "list";
    }

    @PostMapping("/documents")
    public String upload() {
        return "upload";
    }

    @DeleteMapping("/documents/{id}")
    public String delete(@PathVariable("id") String id) {
        return "delete";
    }

    @GetMapping("/llm/settings")
    public String getSettings() {
        return "settings";
    }

    @PutMapping("/llm/settings")
    public String putSettings() {
        return "settings";
    }
}