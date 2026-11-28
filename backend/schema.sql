CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE TABLE IF NOT EXISTS tasks(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id text NOT NULL, name text NOT NULL, prompt text NOT NULL, status text NOT NULL DEFAULT 'Pending', progress int NOT NULL DEFAULT 0, plan jsonb NOT NULL DEFAULT '[]', result jsonb, error_message text, task_type text NOT NULL DEFAULT 'general', tool_id text, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE IF NOT EXISTS tools(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id text NOT NULL, name text NOT NULL, type text NOT NULL, website_url text NOT NULL, capabilities jsonb NOT NULL DEFAULT '[]', enabled boolean NOT NULL DEFAULT true, created_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE IF NOT EXISTS creations(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id text NOT NULL, task_id uuid REFERENCES tasks(id) ON DELETE SET NULL, kind text NOT NULL, title text NOT NULL, mime_type text, storage_url text, created_at timestamptz NOT NULL DEFAULT now());
ALTER TABLE tasks ADD COLUMN IF NOT EXISTS task_type text NOT NULL DEFAULT 'general';
ALTER TABLE tasks ADD COLUMN IF NOT EXISTS tool_id text;
CREATE INDEX IF NOT EXISTS tasks_user_created ON tasks(user_id,created_at DESC);
