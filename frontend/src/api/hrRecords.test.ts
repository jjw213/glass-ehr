import { expect, it } from 'vitest';
import { createMockHrRecordApi } from './hrRecords';

it('데모에서 가족·학력·자격을 삭제하면 해당 기록만 목록에서 사라진다', async () => {
  const api = createMockHrRecordApi();
  const [family, education, license] = await Promise.all([
    api.listFamily(1), api.listEducation(1), api.listLicense(8),
  ]);
  await api.removeFamily(family[0].familyId);
  await api.removeEducation(education[0].educationId);
  await api.removeLicense(license[0].licenseId);

  expect(await api.listFamily(1)).toEqual(family.slice(1));
  expect(await api.listEducation(1)).toEqual(education.slice(1));
  expect(await api.listLicense(8)).toEqual(license.slice(1));
  expect((await api.listChanges(1)).map((change) => change.recordKind)).toEqual(['EDUCATION', 'FAMILY', 'FAMILY']);
  expect((await api.listChanges(8)).map((change) => change.recordKind)).toEqual(['LICENSE', 'LICENSE']);
});
