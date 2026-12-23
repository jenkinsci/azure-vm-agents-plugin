package com.microsoft.azure.vmagent.initscript;

import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.util.InitScriptSamples;
import hudson.Extension;
import hudson.Util;
import hudson.util.FormValidation;
import java.io.IOException;
import java.util.Objects;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.GET;
import org.kohsuke.stapler.verb.POST;

/**
 * A script kept in the template.
 */
public class InlineInitScript extends InitScriptSource {

    private static final long serialVersionUID = 1L;

    private final String script;

    @DataBoundConstructor
    public InlineInitScript(String script) {
        this.script = script;
    }

    @Override
    public String getScript() {
        return script;
    }

    @Override
    public String getInlineScript() {
        return script;
    }

    @Override
    public boolean equals(Object o) {
        // whitespace around the script, such as a final newline, doesn't make it another script
        return o instanceof InlineInitScript other
                && Objects.equals(Util.fixEmptyAndTrim(script), Util.fixEmptyAndTrim(other.script));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(Util.fixEmptyAndTrim(script));
    }

    @Extension(ordinal = 2)
    @Symbol("inline")
    public static class DescriptorImpl extends InitScriptSourceDescriptor {

        @Override
        public String getDisplayName() {
            return "Inline script";
        }

        @POST
        // the form hides the warning for built-in images, which install Java
        public FormValidation doCheckScript(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER) || StringUtils.isNotBlank(value)) {
                return FormValidation.ok();
            }
            return FormValidation.okWithMarkup(Messages.Azure_GC_InitScript_Warn_Msg());
        }

        /**
         * @return a sample script for the script editor
         */
        @GET
        public HttpResponse doSampleInitScript(@QueryParameter String name) throws IOException {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return InitScriptSamples.get(name);
        }
    }
}
