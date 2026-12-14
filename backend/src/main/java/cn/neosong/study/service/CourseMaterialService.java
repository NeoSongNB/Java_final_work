package cn.neosong.study.service;

import cn.neosong.study.exception.ApiException;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

@Service
public class CourseMaterialService {
    private final Resource resource;
    private volatile Map<String, Material> materials;

    public CourseMaterialService(@Value("${app.materials}") String path, ResourceLoader loader) {
        resource = path.startsWith("classpath:") ? loader.getResource(path) : new FileSystemResource(Path.of(path));
    }

    @PostConstruct
    public void load() {
        Map<String, Material> result = new LinkedHashMap<>();
        try (var input = resource.getInputStream()) {
            String raw = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : raw.lines().toList()) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] fields = line.strip().split("\\|", 5);
                if (fields.length != 5 || java.util.Arrays.stream(fields).anyMatch(String::isBlank)
                        || !fields[0].matches("[A-Z0-9-]+")) {
                    throw new IllegalStateException("课程资料行格式错误，应为 ref|章节|标题|摘要|正文");
                }
                var material = new Material(fields[0], fields[1], fields[2], fields[3], fields[4]);
                if (result.putIfAbsent(material.ref(), material) != null) {
                    throw new IllegalStateException("课程资料存在重复 ref");
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 UTF-8 课程资料，请检查 APP_MATERIALS_PATH");
        }
        if (result.isEmpty()) throw new IllegalStateException("课程资料为空");
        materials = Collections.unmodifiableMap(result);
    }

    public List<Summary> listRefs() {
        return materials.values().stream().map(m -> new Summary(m.ref(), m.chapter(), m.title(), m.summary())).toList();
    }

    public Material findByRef(String ref) {
        Material material = materials.get(ref);
        if (material == null) throw ApiException.notFound("课程资料出处");
        return material;
    }

    public boolean contains(String ref) {
        return ref != null && materials.containsKey(ref);
    }

    public List<Material> contents() {
        return List.copyOf(materials.values());
    }

    public record Summary(String ref, String chapter, String title, String summary) {}
    public record Material(String ref, String chapter, String title, String summary, String content) {}
}
