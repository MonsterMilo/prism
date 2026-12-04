//! Loads an agent DLL into a running Java process: `inject <pid> <dll>`. For the Windows smoke test.

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 3 {
        eprintln!("usage: inject <pid> <dll>");
        std::process::exit(2);
    }
    let pid: u32 = args[1].parse().expect("pid");
    match prism_inject::inject(pid, std::path::Path::new(&args[2])) {
        Ok(()) => println!("injected into {pid}"),
        Err(e) => {
            eprintln!("inject failed: {e}");
            std::process::exit(1);
        }
    }
}
