package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

class AzureVMManagementServiceDelegateTrustedLaunchTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ENCRYPTION_AT_HOST =
            "[if(bool(variables('encryptionAtHost')), json('true'), json('null'))]";

    @Test
    void addTrustedLaunchGivenEncryptionAtHostThenKeepsIt() throws IOException {
        // Given
        JsonNode template = loadTemplate("/referenceImageIDTemplateWithManagedDisk.json");
        assertThat(virtualMachine(template).get("properties").get("securityProfile").get("encryptionAtHost").asText(),
                equalTo(ENCRYPTION_AT_HOST));

        // When
        AzureVMManagementServiceDelegate.addTrustedLaunch(template);

        // Then
        JsonNode securityProfile = template.get("variables").get("securityProfileJson");
        assertThat(securityProfile.get("encryptionAtHost"), notNullValue());
        assertThat(securityProfile.get("encryptionAtHost").asText(), equalTo(ENCRYPTION_AT_HOST));
        assertThat(securityProfile.get("securityType").asText(), equalTo("[parameters('securityType')]"));
        assertThat(securityProfile.get("uefiSettings").get("secureBootEnabled").asBoolean(), equalTo(true));
        assertThat(securityProfile.get("uefiSettings").get("vTpmEnabled").asBoolean(), equalTo(true));
        assertThat(virtualMachine(template).get("properties").get("securityProfile").asText(),
                equalTo("[if(equals(parameters('securityType'), 'TrustedLaunch'), "
                        + "variables('securityProfileJson'), null())]"));
    }

    private static JsonNode loadTemplate(String name) throws IOException {
        try (InputStream in = AzureVMManagementServiceDelegate.class.getResourceAsStream(name)) {
            return MAPPER.readTree(in);
        }
    }

    private static JsonNode virtualMachine(JsonNode template) {
        for (JsonNode resource : template.get("resources")) {
            if (resource.get("type").asText().contains("virtualMachine")) {
                return resource;
            }
        }
        throw new AssertionError("template has no virtual machine resource");
    }
}
