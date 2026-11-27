package com.featurevisor.schemas;

import com.featurevisor.cli.SchemaSpecValidator;
import com.featurevisor.sdk.Featurevisor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lets the SDK's CLI run schema specs, found through {@link java.util.ServiceLoader}. */
public final class CliSchemaSpecValidator implements SchemaSpecValidator {
    @Override
    public List<Map<String, Object>> validate(Featurevisor f, String schema, Object value) {
        Schemas schemas = Schemas.create(f);
        try {
            List<Map<String, Object>> issues = new ArrayList<>();
            for (SchemaIssue issue : schemas.validate(schema, value).getIssues()) {
                // An issue as a test result shows it, without the schema key every issue repeats.
                Map<String, Object> described = new LinkedHashMap<>();
                described.put("path", issue.getPath());
                described.put("code", issue.getCode());
                if (issue.getMutation() != null) described.put("mutation", issue.getMutation());
                described.put("message", issue.getMessage());
                described.put("params", issue.getParams());
                issues.add(described);
            }
            return issues;
        } finally {
            schemas.close();
        }
    }
}
