//! API keys kept encrypted for the Windows user (DPAPI), shared by the app and the agent: either
//! one can read what the other saved, other users and other PCs can't.

/// Mixed into the encryption so other programs' DPAPI data can't be passed off as ours.
#[cfg(windows)]
const ENTROPY: &[u8] = b"Prism API keys";

/// Encrypts (`protect`) or decrypts `data`; None when Windows refuses (or not on Windows).
#[cfg(windows)]
pub fn crypt(data: &[u8], protect: bool) -> Option<Vec<u8>> {
    use windows_sys::Win32::Foundation::LocalFree;
    use windows_sys::Win32::Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };
    let input = CRYPT_INTEGER_BLOB {
        cbData: u32::try_from(data.len()).ok()?,
        pbData: data.as_ptr() as *mut u8,
    };
    let entropy = CRYPT_INTEGER_BLOB {
        cbData: ENTROPY.len() as u32,
        pbData: ENTROPY.as_ptr() as *mut u8,
    };
    let mut out = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: std::ptr::null_mut(),
    };
    // SAFETY: the blobs point at live buffers for the call; `out` is filled by Windows and freed
    // with LocalFree after it's copied.
    unsafe {
        let ok = if protect {
            CryptProtectData(
                &input,
                std::ptr::null(),
                &entropy,
                std::ptr::null(),
                std::ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out,
            )
        } else {
            CryptUnprotectData(
                &input,
                std::ptr::null_mut(),
                &entropy,
                std::ptr::null(),
                std::ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out,
            )
        };
        if ok == 0 || out.pbData.is_null() {
            return None;
        }
        let v = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
        LocalFree(out.pbData as _);
        Some(v)
    }
}

#[cfg(not(windows))]
pub fn crypt(_data: &[u8], _protect: bool) -> Option<Vec<u8>> {
    None
}

#[cfg(all(test, windows))]
mod tests {
    #[test]
    fn dpapi_round_trip() {
        let enc = super::crypt(b"my-api-key", true).expect("encrypt");
        assert_ne!(enc, b"my-api-key");
        assert_eq!(super::crypt(&enc, false).expect("decrypt"), b"my-api-key");
        assert!(super::crypt(b"not dpapi data", false).is_none());
    }
}
