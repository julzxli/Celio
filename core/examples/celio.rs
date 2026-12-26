//! Cliente de línea de órdenes para probar el núcleo contra dispositivos reales.
//!
//!   celio pair host puerto código
//!   celio shell host puerto orden...
//!   celio push|pull host puerto origen destino
//!   celio ls host puerto ruta
//!   celio scan ip prefijo

use std::{
    fs,
    io::{self, Read, Write},
    sync::{atomic::AtomicBool, Arc},
    time::Duration,
};

use celio::{
    connection::Connection,
    key::AdbKey,
    pairing, scan,
    sync::{list, Pull, Push, Shell, ShellEvent},
};

fn key() -> io::Result<AdbKey> {
    let path = std::env::temp_dir().join("celio-prueba.key");
    if !path.exists() {
        fs::write(&path, AdbKey::generate()?)?;
    }
    AdbKey::load(&fs::read(path)?, "celio@prueba")
}

fn connect(a: &[String]) -> io::Result<Arc<Connection>> {
    let c = Connection::open(&a[1], a[2].parse().unwrap(), &key()?, Duration::from_secs(30))?;
    eprintln!("{}", c.banner);
    Ok(c)
}

fn main() -> io::Result<()> {
    let a: Vec<String> = std::env::args().skip(1).collect();
    match a[0].as_str() {
        "pair" => println!("{}", pairing::pair(&a[1], a[2].parse().unwrap(), &a[3], &key()?)?),
        "shell" => {
            let mut shell = Shell::open(&connect(&a)?, &a[3..].join(" "))?;
            while let Some(event) = shell.next()? {
                match event {
                    ShellEvent::Stdout(d) => io::stdout().write_all(&d)?,
                    ShellEvent::Stderr(d) => io::stderr().write_all(&d)?,
                    ShellEvent::Exit(code) => std::process::exit(code.into()),
                }
            }
        }
        "push" => {
            let mut push = Push::begin(&connect(&a)?, &a[4], 0o644)?;
            let mut file = fs::File::open(&a[3])?;
            let mut buf = vec![0; 512 * 1024];
            loop {
                match file.read(&mut buf)? {
                    0 => break,
                    n => push.chunk(&buf[..n])?,
                }
            }
            push.finish(1_700_000_000)?;
        }
        "pull" => {
            let mut pull = Pull::begin(&connect(&a)?, &a[3])?;
            let mut file = fs::File::create(&a[4])?;
            while let Some(d) = pull.chunk()? {
                file.write_all(&d)?;
            }
        }
        "ls" => {
            for e in list(&connect(&a)?, &a[3])? {
                println!("{:o} {} {} {}", e.mode, e.size, e.mtime, e.name);
            }
        }
        "scan" => {
            for h in scan::scan(a[1].parse().unwrap(), a[2].parse().unwrap(), &AtomicBool::new(false)) {
                println!("{} {} ms {:?}", h.ip, h.millis, h.ports);
            }
        }
        other => panic!("orden desconocida: {other}"),
    }
    Ok(())
}
