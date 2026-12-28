UPDATE setting
   SET value = CASE WHEN value = default_value THEN '15000' ELSE value END,
       default_value = '15000'
 WHERE name = 'search.describe.max_results';
