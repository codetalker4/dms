SELECT format('DROP DATABASE %I WITH (FORCE)', :'db_name')
WHERE EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db_name')
\gexec
