-- Remove Local Channel (RemoteProtocol.LOCAL): The local directory synchronization connection created by the old version will be cleaned up together with its mount record.
-- Delete the mount first and then delete the connection, without relying on foreign key cascading behavior.
DELETE FROM remote_mounts WHERE connectionId IN (SELECT id FROM remote_connections WHERE protocol = 'LOCAL');
DELETE FROM remote_connections WHERE protocol = 'LOCAL';
