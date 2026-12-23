package com.microsoft.azure.vmagent.builders;

import com.microsoft.azure.vmagent.image.AzureImage;


public class AdvancedImage {

    private AzureImage image;



    private String osType;












    private String agentLaunchMethod;

    private boolean preInstallSsh;

    private String sshConfig;

    private String initScript;

    private String terminateScript;

    private boolean executeInitScriptAsRoot;

    private boolean doNotUseMachineIfInitFails;

    private boolean enableMSI;

    private boolean enableUAMI;

    private String uamiID;

    private String virtualNetworkName;

    private String virtualNetworkResourceGroupName;

    private String subnetName;

    private boolean usePrivateIP;

    private String nsgName;

    private String jvmOptions;

    private String noOfParallelJobs;

    private boolean templateDisabled;

    private String osDiskStorageAccountType;

    public AdvancedImage(AzureImage image,
                         String osType,
                         String agentLaunchMethod,
                         boolean preInstallSsh,
                         String sshConfig,
                         String initScript,
                         String terminateScript,
                         boolean executeInitScriptAsRoot,
                         boolean doNotUseMachineIfInitFails,
                         boolean enableMSI,
                         boolean enableUAMI,
                         String uamiID,
                         String virtualNetworkName,
                         String virtualNetworkResourceGroupName,
                         String subnetName,
                         boolean usePrivateIP,
                         String nsgName,
                         String jvmOptions,
                         String noOfParallelJobs,
                         boolean templateDisabled,
                         String osDiskStorageAccountType) {
        this.image = image;
        this.osType = osType;
        this.agentLaunchMethod = agentLaunchMethod;
        this.preInstallSsh = preInstallSsh;
        this.sshConfig = sshConfig;
        this.initScript = initScript;
        this.terminateScript = terminateScript;
        this.executeInitScriptAsRoot = executeInitScriptAsRoot;
        this.doNotUseMachineIfInitFails = doNotUseMachineIfInitFails;
        this.enableMSI = enableMSI;
        this.enableUAMI = enableUAMI;
        this.uamiID = uamiID;
        this.virtualNetworkName = virtualNetworkName;
        this.virtualNetworkResourceGroupName = virtualNetworkResourceGroupName;
        this.subnetName = subnetName;
        this.usePrivateIP = usePrivateIP;
        this.nsgName = nsgName;
        this.jvmOptions = jvmOptions;
        this.noOfParallelJobs = noOfParallelJobs;
        this.templateDisabled = templateDisabled;
        this.osDiskStorageAccountType = osDiskStorageAccountType;
    }

    public AzureImage getImage() {
        return image;
    }

    public String getOsType() {
        return osType;
    }

    public String getAgentLaunchMethod() {
        return agentLaunchMethod;
    }

    public boolean isPreInstallSsh() {
        return preInstallSsh;
    }

    public String getSshConfig() {
        return sshConfig;
    }

    public String getInitScript() {
        return initScript;
    }

    public String getTerminateScript() {
        return terminateScript;
    }

    public boolean isExecuteInitScriptAsRoot() {
        return executeInitScriptAsRoot;
    }

    public boolean isDoNotUseMachineIfInitFails() {
        return doNotUseMachineIfInitFails;
    }

    public boolean isEnableMSI() {
        return enableMSI;
    }

    public boolean isEnableUAMI() {
        return enableUAMI;
    }

    public String getUamiID() {
        return uamiID;
    }

    public String getVirtualNetworkName() {
        return virtualNetworkName;
    }

    public String getVirtualNetworkResourceGroupName() {
        return virtualNetworkResourceGroupName;
    }

    public String getSubnetName() {
        return subnetName;
    }

    public boolean isUsePrivateIP() {
        return usePrivateIP;
    }

    public String getNsgName() {
        return nsgName;
    }

    public String getJvmOptions() {
        return jvmOptions;
    }

    public String getNoOfParallelJobs() {
        return noOfParallelJobs;
    }

    public boolean isTemplateDisabled() {
        return templateDisabled;
    }

    public String getOsDiskStorageAccountType() {
        return osDiskStorageAccountType;
    }
}
