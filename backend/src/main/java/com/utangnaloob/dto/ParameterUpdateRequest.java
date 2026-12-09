package com.utangnaloob.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of PUT /api/admin/parameters/{paramKey}. Range checks per key are done in AdminService. */
public class ParameterUpdateRequest {

    @NotBlank(message = "Parameter value cannot be blank")
    @Size(max = 255, message = "Parameter value must be at most 255 characters")
    private String paramValue;

    public String getParamValue() {
        return paramValue;
    }

    public void setParamValue(String paramValue) {
        this.paramValue = paramValue;
    }
}
