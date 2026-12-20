package com.soultechnologies.soulmindx.integrations.device;

interface IShizukuShellService {
    String executeCommand(String command, int timeoutSeconds);
    void destroy();
}
