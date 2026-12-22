//! A file mapped read-only, unmapped when dropped.
use std::ffi::c_void;
use std::fs::File;
use std::os::fd::AsRawFd;

const PROT_READ: i32 = 1;
const MAP_PRIVATE: i32 = 2;

unsafe extern "C" {
    // The offset is always 0; `isize` is the C `long` / `off_t` of 32-bit Android and of 64-bit hosts.
    fn mmap(addr: *mut c_void, len: usize, prot: i32, flags: i32, fd: i32, offset: isize) -> *mut c_void;
    fn munmap(addr: *mut c_void, len: usize) -> i32;
}

pub struct Mapping {
    at: *mut c_void,
    len: usize,
}

// The mapping is read-only and belongs to no thread.
unsafe impl Send for Mapping {}

impl Mapping {
    pub fn open(path: &str) -> Result<Mapping, String> {
        let error = |e: std::io::Error| format!("{path}: {e}");
        let file = File::open(path).map_err(error)?;
        let len = usize::try_from(file.metadata().map_err(error)?.len()).map_err(|_| format!("{path} is too large"))?;
        if len == 0 {
            return Err(format!("{path} is empty"));
        }
        let at = unsafe { mmap(std::ptr::null_mut(), len, PROT_READ, MAP_PRIVATE, file.as_raw_fd(), 0) };
        if at as isize == -1 {
            return Err(error(std::io::Error::last_os_error()));
        }
        Ok(Mapping { at, len })
    }

    pub fn bytes(&self) -> &[u8] {
        unsafe { std::slice::from_raw_parts(self.at.cast(), self.len) }
    }
}

impl Drop for Mapping {
    fn drop(&mut self) {
        unsafe { munmap(self.at, self.len) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_and_empty_files_are_errors() {
        assert!(Mapping::open("/nonexistent/model.gguf").is_err());
        assert!(Mapping::open("/dev/null").is_err());
    }
}
