package com.promptlab.providers;

/** Common interface implemented once per provider. Implementations must be thread-safe. */
public interface ModelAdapter {
    String providerCode();

    /** Executes one non-streaming call. Throws {@link ProviderException} for any failure; never fakes success. */
    ProviderResult execute(ProviderRequest request);
}
