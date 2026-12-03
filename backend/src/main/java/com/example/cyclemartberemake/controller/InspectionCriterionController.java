// File: cyclemartberemake/controller/InspectionCriterionController.java
package com.example.cyclemartberemake.controller;

import com.example.cyclemartberemake.entity.InspectionCriterion;
import com.example.cyclemartberemake.repository.InspectionCriterionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/inspection-criteria")
@RequiredArgsConstructor
public class InspectionCriterionController {

    private final InspectionCriterionRepository repository;

    // Lấy tất cả (Cho Admin quản lý)
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping
    public List<InspectionCriterion> getAll() {
        return repository.findAll();
    }

    // Lấy danh sách đang hoạt động (Cho Inspector & trang chi tiết xe)
    @GetMapping("/active")
    public List<InspectionCriterion> getActive() {
        return repository.findByIsActiveTrue();
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping
    public InspectionCriterion create(@RequestBody InspectionCriterion criterion) {
        return repository.save(criterion);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/{id}")
    public InspectionCriterion update(@PathVariable Long id, @RequestBody InspectionCriterion data) {
        InspectionCriterion existing = repository.findById(id).orElseThrow();
        existing.setName(data.getName());
        existing.setDescription(data.getDescription());
        existing.setIsActive(data.getIsActive());
        return repository.save(existing);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        repository.deleteById(id);
    }
}
