use std::sync::{Arc, Mutex};

use jiff::{SignedDuration, Timestamp};
use lodestar_backend::Clock;

#[derive(Clone)]
pub struct FakeClock {
    now: Arc<Mutex<Timestamp>>,
}

impl FakeClock {
    pub fn new(start: Timestamp) -> Self {
        Self {
            now: Arc::new(Mutex::new(start)),
        }
    }

    #[allow(dead_code)]
    pub fn advance(&self, delta: SignedDuration) {
        let mut guard = self.now.lock().unwrap();
        *guard = guard.checked_add(delta).unwrap();
    }
}

impl Clock for FakeClock {
    fn now(&self) -> Timestamp {
        *self.now.lock().unwrap()
    }
}
