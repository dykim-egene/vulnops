package com.vulnops;

import org.springframework.boot.SpringApplication;

public class TestVulnopsApplication {

  public static void main(String[] args) {
    SpringApplication.from(VulnopsApplication::main)
        .with(TestcontainersConfiguration.class)
        .run(args);
  }
}
