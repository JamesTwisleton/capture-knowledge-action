package com.cka.testsupport;

import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

/** The application scans its own package, which on the test classpath holds other tests' beans. */
public class NoTestConfiguration extends TypeExcludeFilter {
    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        return reader.getClassMetadata().getClassName().contains("Test");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof NoTestConfiguration;
    }

    @Override
    public int hashCode() {
        return 1;
    }
}
