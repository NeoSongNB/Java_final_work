package cn.neosong.study.controller;

import cn.neosong.study.dto.ApiResponse;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.service.CourseMaterialService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class SupportController {
    private final Database database;
    private final CourseMaterialService materials;

    public SupportController(Database database, CourseMaterialService materials) {
        this.database = database;
        this.materials = materials;
    }

    @GetMapping("/materials")
    ApiResponse<List<CourseMaterialService.Summary>> materials() {
        return ApiResponse.ok(materials.listRefs());
    }

    @GetMapping("/materials/{ref}")
    ApiResponse<CourseMaterialService.Material> material(@PathVariable String ref) {
        return ApiResponse.ok(materials.findByRef(ref));
    }

    @GetMapping("/health")
    ApiResponse<Map<String, Object>> health() {
        database.read(connection -> {
            try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM plans");
                 var result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        });
        return ApiResponse.ok(Map.of("status", "UP", "application", "UP", "database", "UP",
                "materials", "UP", "materialCount", materials.listRefs().size()));
    }
}
