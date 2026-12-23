package com.microsoft.azure.vmagent;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import java.util.Collection;
import java.util.Set;
import jenkins.model.Jenkins;
import jenkins.model.Tab;
import jenkins.model.TransientActionFactory;

/**
 * The tab of a cloud's agent templates, on the experimental agent page. Tabs aren't shown in side panels, so the
 * cloud's side panel keeps its own link.
 */
public class TemplatesTab extends Tab {

    public TemplatesTab(AzureVMCloud cloud) {
        super(cloud);
    }

    @Override
    public String getDisplayName() {
        return Messages.TemplatesTab_DisplayName();
    }

    @Override
    public String getIconFileName() {
        return "symbol-details";
    }

    @Override
    public String getUrlName() {
        return "templates";
    }

    @Extension
    public static final class Factory extends TransientActionFactory<AzureVMCloud> {

        @Override
        public Class<AzureVMCloud> type() {
            return AzureVMCloud.class;
        }

        @NonNull
        @Override
        public Collection<? extends Tab> createFor(@NonNull AzureVMCloud cloud) {
            if (!Jenkins.get().hasPermission(Jenkins.SYSTEM_READ)) {
                return Set.of();
            }
            return Set.of(new TemplatesTab(cloud));
        }
    }
}
