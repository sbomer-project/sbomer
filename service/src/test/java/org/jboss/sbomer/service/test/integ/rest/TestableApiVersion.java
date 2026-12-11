package org.jboss.sbomer.service.test.integ.rest;

import lombok.Getter;

@Getter
public enum TestableApiVersion {
    V1BETA1("v1beta1");

    final String name;

    TestableApiVersion(String name) {
        this.name = name;
    }

    @Override
    public String toString() {
        return name;
    }

    public String generationsPath() {
        return String.format("/api/%s/generations", name);
    }

    public String manifestsPath() {
        return String.format("/api/%s/manifests", name);
    }
}
