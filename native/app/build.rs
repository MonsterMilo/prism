// Embeds the agent DLL and the core jar into Prism.exe so the app is a single file, and gives the
// Windows exe its icon, version info and manifest.
// Set PRISM_AGENT_DLL and PRISM_CORE_JAR (build.sh and CI do). Without them the app looks for
// prism_agent.dll and prism-core.jar next to the exe instead (handy while developing).
use std::{env, fs, path::Path};

fn main() {
    let out = env::var("OUT_DIR").unwrap();
    for (var, name) in [
        ("PRISM_AGENT_DLL", "agent.bin"),
        ("PRISM_CORE_JAR", "core.bin"),
    ] {
        println!("cargo:rerun-if-env-changed={var}");
        let dest = Path::new(&out).join(name);
        match env::var(var) {
            Ok(src) if !src.is_empty() => {
                println!("cargo:rerun-if-changed={src}");
                fs::copy(&src, &dest).unwrap_or_else(|e| panic!("{var}={src}: {e}"));
            }
            _ => fs::write(&dest, b"").unwrap(),
        }
    }
    windows_resources();
}

/// Icon, version info (name, publisher, version: what Explorer and Windows' prompts show) and a
/// manifest asking for no admin rights. On MSVC builds, static imports (opengl32, crypt32...) are
/// loaded from System32 only, never from the exe's folder, so a DLL dropped next to Prism.exe in
/// Downloads can't get loaded into it.
fn windows_resources() {
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    if env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc") {
        println!("cargo:rustc-link-arg-bins=/DEPENDENTLOADFLAG:0x800");
    }
    println!("cargo:rerun-if-changed=prism.ico");
    println!("cargo:rerun-if-changed=app.manifest");
    let version = env::var("CARGO_PKG_VERSION").unwrap();
    let mut res = winresource::WindowsResource::new();
    res.set_icon("prism.ico")
        .set_manifest_file("app.manifest")
        .set("ProductName", "Prism")
        .set("FileDescription", "Prism")
        .set("CompanyName", "Prism (open source)")
        .set("LegalCopyright", "MIT License, github.com/MonsterMilo/prism")
        .set("OriginalFilename", "Prism.exe")
        .set("InternalName", "Prism")
        .set("ProductVersion", &version)
        .set("FileVersion", &version);
    res.compile().expect("Windows resources (icon, version info, manifest)");
}
