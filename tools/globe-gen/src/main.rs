//! `cargo run --release -- <out>`: the globe's dots, precomputed so
//! Android needs no country-boundaries data at runtime. Format (little-endian): three sections, each a u32
//! count then `count` records of i16 lat*100, i16 lon*100, 2 bytes ISO code ("  " = sea):
//! 1. land, 2.2° grid; 2. sea specks, 2.2° grid; 3. land, 0.8° grid (the connected country's highlight).
//! Data: OpenStreetMap contributors, ODbL (via country-boundaries).

use country_boundaries::{BOUNDARIES_ODBL_60X30, CountryBoundaries, LatLon};

fn grid(step: f32) -> impl Iterator<Item = (f32, f32)> {
    let mut lat = -84f32;
    std::iter::from_fn(move || {
        if lat > 84. {
            return None;
        }
        let la = lat;
        lat += step;
        let lstep = step / la.to_radians().cos().max(0.2);
        let n = (360. / lstep).ceil() as usize;
        Some((0..n).map(move |i| (la, -180. + i as f32 * lstep)))
    })
    .flatten()
}

fn main() {
    let out = std::env::args().nth(1).expect("usage: globe-gen <out>");
    let b = CountryBoundaries::from_reader(BOUNDARIES_ODBL_60X30).expect("bundled boundaries");
    let cc = |lat: f32, lon: f32| -> Option<String> {
        let ll = LatLon::new(lat as f64, lon as f64).ok()?;
        b.ids(ll).into_iter().find(|id| id.len() == 2).map(str::to_string)
    };
    let (mut land, mut sea, mut fine) = (Vec::new(), Vec::new(), Vec::new());
    for (lat, lon) in grid(2.2) {
        match cc(lat, lon) {
            Some(c) => land.push((lat, lon, c)),
            None if ((lat + lon) / 2.2).round().rem_euclid(3.) == 0. => sea.push((lat, lon, "  ".to_string())),
            None => {}
        }
    }
    for (lat, lon) in grid(0.8) {
        if let Some(c) = cc(lat, lon) {
            fine.push((lat, lon, c));
        }
    }
    let mut buf = Vec::new();
    for sec in [&land, &sea, &fine] {
        buf.extend((sec.len() as u32).to_le_bytes());
        for (lat, lon, c) in sec.iter() {
            buf.extend(((lat * 100.).round() as i16).to_le_bytes());
            buf.extend(((lon * 100.).round() as i16).to_le_bytes());
            buf.extend(&c.as_bytes()[..2]);
        }
    }
    std::fs::write(&out, &buf).expect("write");
    println!("land {} sea {} fine {} -> {} bytes", land.len(), sea.len(), fine.len(), buf.len());
}
