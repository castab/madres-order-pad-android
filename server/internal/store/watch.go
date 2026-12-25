package store

// Watch reports later changes to the queue or to who is signed in, until stop is
// called.
func (s *Store) Watch() (changes <-chan struct{}, stop func()) { return s.watchers.Watch() }

// changed must be called only after the change is committed.
func (s *Store) changed() { s.watchers.Changed() }

// changedIf passes err on, reporting a change when there is none.
func (s *Store) changedIf(err error) error {
	if err == nil {
		s.changed()
	}
	return err
}
