package com.microsoft.azure.vmagent.availability;

import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Descriptor;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

public class NoAvailabilityRequired extends AzureAvailabilityType {

    @DataBoundConstructor
    public NoAvailabilityRequired() {
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof NoAvailabilityRequired;
    }

    @Override
    public int hashCode() {
        return NoAvailabilityRequired.class.hashCode();
    }

    @Extension
    @Symbol("none")
    public static final class DescriptorImpl extends Descriptor<AzureAvailabilityType> {
        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.noAvailabilityRequired();
        }
    }
}
