package com.microsoft.azure.vmagent.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;

/**
 * The sample initialization scripts from {@code docs/init-scripts}, offered on the agent template page.
 */
@Restricted(NoExternalUse.class)
public final class InitScriptSamples {

    private static final Map<String, String> SAMPLES = Map.of(
            "linux-inbound-agent", "linux-inbound-agent.sh",
            "windows-ssh", "windows-ssh.ps1",
            "windows-inbound-agent", "windows-inbound-agent.ps1");

    private InitScriptSamples() {
    }

    /**
     * @param name one of the sample names, e.g. {@code windows-inbound-agent}
     * @return the sample as plain text, or not found for an unknown name
     */
    public static HttpResponse get(String name) throws IOException {
        String file = name == null ? null : SAMPLES.get(name);
        if (file == null) {
            return HttpResponses.notFound();
        }
        try (InputStream in = InitScriptSamples.class.getResourceAsStream(
                "/com/microsoft/azure/vmagent/init-scripts/" + file)) {
            if (in == null) {
                return HttpResponses.notFound();
            }
            return HttpResponses.text(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
